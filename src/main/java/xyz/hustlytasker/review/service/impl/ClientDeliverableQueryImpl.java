package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.MuxPlaybackTokenIssuer;
import xyz.hustlytasker.review.portal.ClientDeliverableQuery;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ClientDeliverableQueryImpl implements ClientDeliverableQuery {

    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;
    private final MuxPlaybackTokenIssuer tokenIssuer;
    private final TaskRepository taskRepository;
    private final ReviewActivityRepository activityRepository;

    @Override
    @Transactional(readOnly = true)
    public Map<String, DeliverablePreview> previews(Collection<String> workspaceIds, Collection<String> taskIds) {
        Map<String, DeliverablePreview> out = new HashMap<>();
        shownByTask(workspaceIds, taskIds).forEach((taskId, shown) -> {
            ReviewVersion v = shown.version();
            boolean playable = v.getMediaKind() == ReviewMediaKind.VIDEO
                    && v.getPipelineStatus() == ReviewPipelineStatus.READY
                    && v.getMuxPlaybackId() != null;
            LocalDateTime uploadedAt = v.getCreatedAt();
            out.put(taskId, new DeliverablePreview(
                    v.getVersionNumber(),
                    v.getSizeBytes(),
                    v.getMediaKind() == null ? null : v.getMediaKind().name(),
                    playable ? v.getDurationMs() : null,
                    uploadedAt,
                    playable ? v.getMuxPlaybackId() : null,
                    playable ? tokenIssuer.issue(v.getMuxPlaybackId(), MuxPlaybackTokenIssuer.Audience.THUMBNAIL) : null));
        });
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, ShownVersion> shownVersions(Collection<String> workspaceIds, Collection<String> taskIds) {
        Map<String, ShownVersion> out = new HashMap<>();
        shownByTask(workspaceIds, taskIds).forEach((taskId, shown) -> out.put(taskId, new ShownVersion(
                shown.asset().getId(), shown.version().getId(), shown.version().getVersionNumber())));
        return out;
    }

    /** One task's card: the output and the version of it the client is shown. */
    private record Shown(ReviewAsset asset, ReviewVersion version) {
    }

    /**
     * The one rule behind {@link #previews} and {@link #shownVersions}: per task, the newest output the client was sent, at
     * the version they saw (see the two steps below). Tasks whose card shows nothing are absent.
     */
    private Map<String, Shown> shownByTask(Collection<String> workspaceIds, Collection<String> taskIds) {
        if (workspaceIds.isEmpty() || taskIds.isEmpty()) {
            return Map.of();
        }
        List<ReviewAsset> assets = assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(workspaceIds, taskIds);
        Map<String, ReviewVersion> currentById = versionRepository.findAllById(assets.stream()
                        .map(ReviewAsset::getCurrentVersionId).filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));
        Map<String, ReviewVersion> shownByAsset = new HashMap<>();
        assets.forEach(a -> {
            ReviewVersion head = currentById.get(a.getCurrentVersionId());
            if (head != null) {
                shownByAsset.put(a.getId(), head);
            }
        });
        capClosedTasksAtWhatTheClientSaw(workspaceIds, taskIds, assets, shownByAsset);
        keepOnlySentCutsOfOpenTasks(taskIds, assets, shownByAsset);

        // The newest output the client was sent (a new upload during client review revokes the link and takes the task
        // off the client's side until it is sent again).
        Map<String, ReviewAsset> latestByTask = new HashMap<>();
        assets.stream()
                .filter(a -> shownByAsset.containsKey(a.getId()))
                .sorted(Comparator.comparing(ReviewAsset::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .forEach(a -> latestByTask.put(a.getTaskId(), a));

        Map<String, Shown> out = new HashMap<>();
        latestByTask.forEach((taskId, asset) -> out.put(taskId, new Shown(asset, shownByAsset.get(asset.getId()))));
        return out;
    }

    /**
     * Spec v2 R5 / principle 3 (W1 fix): the client only ever sees a cut someone sent or approved. On an open task V7 keeps
     * that true — a new cut pulls the task back to internal review, which the portal shows as in progress, with no media.
     * A closed task is never rewritten by an event (R1), so a cut uploaded after it closed becomes the head while the
     * client still sees the task: show the newest cut that was ready when it closed (Hoàn tất) or when the client decided
     * in the portal, never a later one. An output created after that shows nothing. No moment known (old data): the head,
     * as before.
     */
    private void capClosedTasksAtWhatTheClientSaw(Collection<String> workspaceIds, Collection<String> taskIds,
                                                  List<ReviewAsset> assets, Map<String, ReviewVersion> shownByAsset) {
        Map<String, LocalDateTime> cutoffByTask = new HashMap<>();
        for (Task task : taskRepository.findAllById(taskIds)) {
            LocalDateTime cutoff = closedCutoff(task);
            if (cutoff != null && workspaceIds.contains(task.getWorkspaceId())) {
                cutoffByTask.put(task.getId(), cutoff);
            }
        }
        List<ReviewAsset> capped = assets.stream().filter(a -> cutoffByTask.containsKey(a.getTaskId())).toList();
        if (capped.isEmpty()) {
            return;
        }
        Map<String, List<ReviewVersion>> readyByAsset = versionRepository
                .findByWorkspaceIdInAndAssetIdInAndPipelineStatusAndDeletedAtIsNull(workspaceIds,
                        capped.stream().map(ReviewAsset::getId).toList(), ReviewPipelineStatus.READY).stream()
                .collect(Collectors.groupingBy(ReviewVersion::getAssetId));
        for (ReviewAsset asset : capped) {
            LocalDateTime cutoff = cutoffByTask.get(asset.getTaskId());
            ReviewVersion shown = readyByAsset.getOrDefault(asset.getId(), List.of()).stream()
                    .filter(v -> v.getVersionNumber() != null && !readyAt(v).isAfter(cutoff))
                    .max(Comparator.comparing(ReviewVersion::getVersionNumber))
                    .orElse(null);
            if (shown == null) {
                shownByAsset.remove(asset.getId());
            } else {
                shownByAsset.put(asset.getId(), shown);
            }
        }
    }

    /**
     * Spec v2 R5 (W3 fix): on an open task the card shows a cut the client was sent — the head of an output that went out
     * with a send ({@code TASK_SENT_TO_CLIENT}, one row per cut per send) after that head was ready. Before, it was simply
     * the task's newest-created output: a parent sent with only the cut on screen (T1 off, Q1-B), or a task with a second
     * output nobody sent, showed the client the version number and poster of an output they were never sent.
     */
    private void keepOnlySentCutsOfOpenTasks(Collection<String> taskIds, List<ReviewAsset> assets,
                                             Map<String, ReviewVersion> shownByAsset) {
        Map<String, Task> open = new HashMap<>();
        for (Task task : taskRepository.findAllById(taskIds)) {
            if (!Boolean.TRUE.equals(task.getIsArchived()) && !TaskStatusCatalog.TERMINAL.contains(task.getStatus())) {
                open.put(task.getId(), task);
            }
        }
        Map<String, List<ReviewAsset>> openByWorkspace = assets.stream()
                .filter(a -> open.containsKey(a.getTaskId()) && shownByAsset.containsKey(a.getId()))
                .collect(Collectors.groupingBy(ReviewAsset::getWorkspaceId));
        openByWorkspace.forEach((workspaceId, candidates) -> {
            Map<String, LocalDateTime> lastSent = new HashMap<>();
            for (ReviewActivity sent : activityRepository.findByWorkspaceIdAndAssetIdInAndTypeOrderByCreatedAtAsc(
                    workspaceId, candidates.stream().map(ReviewAsset::getId).toList(),
                    ReviewActivityTypes.TASK_SENT_TO_CLIENT)) {
                if (sent.getAssetId() != null && sent.getCreatedAt() != null) {
                    lastSent.merge(sent.getAssetId(), sent.getCreatedAt(), (a, b) -> a.isAfter(b) ? a : b);
                }
            }
            for (ReviewAsset asset : candidates) {
                LocalDateTime at = lastSent.get(asset.getId());
                if (at == null || readyAt(shownByAsset.get(asset.getId())).isAfter(at)) {
                    shownByAsset.remove(asset.getId());
                }
            }
        });
    }

    /** When a closed task stopped taking new cuts for the client: its Hoàn tất, else the client's portal decision. */
    private static LocalDateTime closedCutoff(Task task) {
        boolean closed = Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.TERMINAL.contains(task.getStatus());
        if (!closed) {
            return null;
        }
        if (TaskStatusCatalog.COMPLETED.equals(task.getStatus()) && task.getCompletedAt() != null) {
            return task.getCompletedAt();
        }
        return task.getClientReview() == null ? null : task.getClientReviewedAt();
    }

    /** Rows from before {@code readyAt} existed: the upload time, which is never later than READY. */
    private static LocalDateTime readyAt(ReviewVersion version) {
        if (version.getReadyAt() != null) {
            return version.getReadyAt();
        }
        return version.getCreatedAt() == null ? LocalDateTime.MIN : version.getCreatedAt();
    }
}
