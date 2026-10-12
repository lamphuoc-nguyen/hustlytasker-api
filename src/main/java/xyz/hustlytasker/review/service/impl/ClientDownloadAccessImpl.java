package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.portal.ClientDownloadAccess;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.util.ClientDownloadRule;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * VX-R02 — {@link ClientDownloadAccess} over {@link ClientDownloadRule}, so both client surfaces read one rule.
 *
 * <p>Spec v2 R5 (W3 fix): the portal lists every READY version of every asset of the client's tasks, so the agency's
 * policy alone ("ALWAYS", or a MANUAL grant) offered cuts nobody sent — a v3 back in internal review after V7 showed up
 * in the client's Files tab, downloadable. A version is offered only when it reached the client: its cut went out with a
 * send ({@code TASK_SENT_TO_CLIENT}, written per cut by every send since F07) after the version was ready — or the task
 * is Hoàn tất (the admin's approval of its work, also on the internal path that never went through a send), up to the
 * moment it closed (R1: a cut uploaded afterwards never is).
 */
@Service
@RequiredArgsConstructor
public class ClientDownloadAccessImpl implements ClientDownloadAccess {

    private final ClientDownloadRule rule;
    private final ReviewVersionRepository versionRepository;
    private final ReviewActivityRepository activityRepository;
    private final TaskRepository taskRepository;

    @Override
    @Transactional(readOnly = true)
    public Set<String> downloadableVersions(String workspaceId, Map<String, String> versionIdToTaskId) {
        if (versionIdToTaskId == null || versionIdToTaskId.isEmpty()) {
            return Set.of();
        }
        Map<String, Task> tasks = taskRepository.findAllById(versionIdToTaskId.values().stream()
                        .filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(Task::getId, Function.identity()));
        Map<String, ReviewVersion> versions = versionRepository.findAllById(versionIdToTaskId.keySet()).stream()
                .collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));
        Map<String, LocalDateTime> lastSentByAsset = lastSentByAsset(workspaceId, versions.values());

        Set<String> allowed = new HashSet<>();
        versionIdToTaskId.forEach((versionId, taskId) -> {
            Task task = taskId == null ? null : tasks.get(taskId);
            ReviewVersion version = versions.get(versionId);
            if (task == null || version == null) {
                // No task behind it: no agency policy to read, and the portal only ever lists a client's own work.
                return;
            }
            if (!sentToTheClient(task, version, lastSentByAsset.get(version.getAssetId()))) {
                return;
            }
            if (rule.forTask(workspaceId, task, version) == ClientDownloadRule.Outcome.ALLOWED) {
                allowed.add(versionId);
            }
        });
        return allowed;
    }

    /** When each cut last went to the client — the send's own activity row, one per cut per send. */
    private Map<String, LocalDateTime> lastSentByAsset(String workspaceId, java.util.Collection<ReviewVersion> versions) {
        List<String> assetIds = versions.stream().map(ReviewVersion::getAssetId).filter(Objects::nonNull).distinct().toList();
        Map<String, LocalDateTime> out = new HashMap<>();
        if (assetIds.isEmpty()) {
            return out;
        }
        for (ReviewActivity sent : activityRepository.findByWorkspaceIdAndAssetIdInAndTypeOrderByCreatedAtAsc(
                workspaceId, assetIds, ReviewActivityTypes.TASK_SENT_TO_CLIENT)) {
            if (sent.getAssetId() != null && sent.getCreatedAt() != null) {
                out.merge(sent.getAssetId(), sent.getCreatedAt(), (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        return out;
    }

    /**
     * R5: did this version reach the client? Ready by the last send of its cut, or the task is Hoàn tất and the version
     * was ready by then. A version ready after the last send (a new head back in internal review) never is.
     */
    static boolean sentToTheClient(Task task, ReviewVersion version, LocalDateTime lastSent) {
        LocalDateTime readyAt = version.getReadyAt() != null ? version.getReadyAt() : version.getCreatedAt();
        if (TaskStatusCatalog.COMPLETED.equals(task.getStatus())) {
            return task.getCompletedAt() == null || readyAt == null || !readyAt.isAfter(task.getCompletedAt());
        }
        return lastSent != null && readyAt != null && !readyAt.isAfter(lastSent);
    }
}
