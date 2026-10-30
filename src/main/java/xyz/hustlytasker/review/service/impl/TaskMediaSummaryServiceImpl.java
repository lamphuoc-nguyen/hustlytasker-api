package xyz.hustlytasker.review.service.impl;

import xyz.hustlytasker.task.util.TaskStatusCatalog;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.response.TaskMediaSummaryResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.MuxPlaybackTokenIssuer;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.TaskMediaSummaryService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TaskMediaSummaryServiceImpl implements TaskMediaSummaryService {

    private final WorkspaceAccessService workspaceAccessService;
    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewCommentRepository commentRepository;
    private final xyz.hustlytasker.review.repository.ReviewActivityRepository activityRepository;
    private final MuxPlaybackTokenIssuer tokenIssuer;
    private final xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository workspaceMemberRepository;
    private final xyz.hustlytasker.task.repository.TaskRepository taskRepository;
    private final xyz.hustlytasker.task.util.StartGate startGate;

    @Override
    @Transactional(readOnly = true)
    public List<TaskMediaSummaryResponse> summarize(String callerUserId, String workspaceId, Collection<String> taskIds) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        Set<String> ids = taskIds == null ? Set.of() : taskIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (ids.size() > MAX_TASKS) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        // Editor scope: an editor gets the summaries of their own tasks; other ids are dropped, like a foreign id.
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(member -> xyz.hustlytasker.task.util.TaskAccessGuard.isAdmin(member.getRole()))
                .orElse(false);
        if (!admin && !ids.isEmpty()) {
            Set<String> mine = new java.util.HashSet<>(taskRepository.findAssignedTaskIds(workspaceId, callerUserId));
            ids = ids.stream().filter(mine::contains).collect(Collectors.toSet());
            // Start gate (V107): no media summary (posters, versions, feedback counts) for the editor's tasks they have not
            // started while the workspace requires Start — the tasks are read only while the switch is on.
            if (!ids.isEmpty() && startGate.switchedOn(workspaceId)) {
                Set<String> locked = startGate.lockedIds(callerUserId, taskRepository.findAllById(ids));
                ids = ids.stream().filter(id -> !locked.contains(id)).collect(Collectors.toSet());
            }
        }
        if (ids.isEmpty()) {
            return List.of();
        }

        // Scoped to the workspace in the query itself — a foreign task id matches nothing.
        List<ReviewAsset> assets = assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(List.of(workspaceId), ids);
        Map<String, ReviewVersion> currentById = versionRepository.findAllById(assets.stream()
                        .map(ReviewAsset::getCurrentVersionId).filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));
        Map<String, java.time.LocalDateTime> teamApprovedAt = teamApprovals(workspaceId, assets, currentById);
        Map<String, Long> openFeedbackByVersion = new HashMap<>();
        if (!currentById.isEmpty()) {
            for (Object[] row : commentRepository.countOpenThreadsByVersionIdIn(currentById.keySet())) {
                openFeedbackByVersion.put((String) row[0], (Long) row[1]);
            }
        }
        Map<String, Long> openFeedbackAllVersionsByAsset = openFeedbackAllVersions(workspaceId, assets);

        Map<String, List<ReviewAsset>> byTask = new LinkedHashMap<>();
        assets.stream()
                // Oldest output first — the poster is the task's first deliverable, stable as more are added.
                .sorted(Comparator.comparing(ReviewAsset::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .forEach(a -> byTask.computeIfAbsent(a.getTaskId(), k -> new ArrayList<>()).add(a));

        List<TaskMediaSummaryResponse> out = new ArrayList<>();
        byTask.forEach((taskId, taskAssets) -> {
            List<TaskMediaSummaryResponse.Output> outputs = taskAssets.stream()
                    .map(asset -> toOutput(asset, currentById.get(asset.getCurrentVersionId()), openFeedbackByVersion,
                            teamApprovedAt.get(asset.getId()),
                            openFeedbackAllVersionsByAsset.getOrDefault(asset.getId(), 0L).intValue()))
                    .toList();
            Integer latest = outputs.stream().map(TaskMediaSummaryResponse.Output::getVersionNumber)
                    .filter(Objects::nonNull).max(Integer::compare).orElse(null);
            // The poster is the first output with a playable video — its token is already signed on the output.
            TaskMediaSummaryResponse.Output poster = outputs.stream()
                    .filter(o -> o.getThumbnailToken() != null).findFirst().orElse(null);
            out.add(TaskMediaSummaryResponse.builder()
                    .taskId(taskId)
                    .outputCount(outputs.size())
                    .latestVersion(latest)
                    .playbackId(poster == null ? null : poster.getPlaybackId())
                    .thumbnailToken(poster == null ? null : poster.getThumbnailToken())
                    .durationMs(poster == null ? null : poster.getDurationMs())
                    .openFeedbackCount(outputs.stream().mapToInt(TaskMediaSummaryResponse.Output::getOpenFeedbackCount).sum())
                    .openFeedbackAllVersions(outputs.stream()
                            .mapToInt(TaskMediaSummaryResponse.Output::getOpenFeedbackAllVersions).sum())
                    .outputs(outputs)
                    .build());
        });
        return out;
    }

    /**
     * VX-E11 — per asset, when the team approved its current version: the latest team status change made since that
     * version became current, if it set "Hoàn tất". Only the team's own status control writes ASSET_STATUS_CHANGED (the
     * client's decisions are GUEST_DECISION_*), and clearing the decisions on the way to the client writes none — so an
     * approval stays visible after the parent moves on.
     */
    private Map<String, java.time.LocalDateTime> teamApprovals(String workspaceId, List<ReviewAsset> assets,
                                                              Map<String, ReviewVersion> currentById) {
        Map<String, java.time.LocalDateTime> since = new HashMap<>();
        for (ReviewAsset asset : assets) {
            ReviewVersion current = asset.getCurrentVersionId() == null ? null : currentById.get(asset.getCurrentVersionId());
            if (current != null) {
                since.put(asset.getId(), current.getReadyAt() != null ? current.getReadyAt() : current.getCreatedAt());
            }
        }
        if (since.isEmpty()) {
            return Map.of();
        }
        Map<String, xyz.hustlytasker.review.entity.ReviewActivity> latest = new HashMap<>();
        for (xyz.hustlytasker.review.entity.ReviewActivity a : activityRepository.findByWorkspaceIdAndAssetIdInAndTypeOrderByCreatedAtAsc(
                workspaceId, since.keySet(), xyz.hustlytasker.review.util.ReviewActivityTypes.ASSET_STATUS_CHANGED)) {
            java.time.LocalDateTime from = since.get(a.getAssetId());
            if (from != null && a.getCreatedAt() != null && !a.getCreatedAt().isBefore(from)) {
                latest.put(a.getAssetId(), a);
            }
        }
        Map<String, java.time.LocalDateTime> out = new HashMap<>();
        latest.forEach((assetId, a) -> {
            if (a.getMeta() instanceof Map<?, ?> meta && TaskStatusCatalog.COMPLETED.equals(meta.get("toStatus"))) {
                out.put(assetId, a.getCreatedAt());
            }
        });
        return out;
    }

    /**
     * UX core-flow B6 — per live output, the open feedback on all its live versions: every non-trashed version of these
     * (already workspace-scoped, live) assets, then the same open-thread count the current-version figure uses
     * ({@code countOpenThreadsByVersionIdIn}: live, unresolved, top-level). Two queries for the whole page.
     */
    private Map<String, Long> openFeedbackAllVersions(String workspaceId, List<ReviewAsset> assets) {
        if (assets.isEmpty()) {
            return Map.of();
        }
        Map<String, String> assetByVersion = new HashMap<>();
        for (ReviewVersion version : versionRepository.findByWorkspaceIdAndAssetIdInAndDeletedAtIsNull(workspaceId,
                assets.stream().map(ReviewAsset::getId).toList())) {
            assetByVersion.put(version.getId(), version.getAssetId());
        }
        Map<String, Long> out = new HashMap<>();
        if (assetByVersion.isEmpty()) {
            return out;
        }
        for (Object[] row : commentRepository.countOpenThreadsByVersionIdIn(assetByVersion.keySet())) {
            String assetId = assetByVersion.get((String) row[0]);
            if (assetId != null) {
                out.merge(assetId, (Long) row[1], Long::sum);
            }
        }
        return out;
    }

    private TaskMediaSummaryResponse.Output toOutput(ReviewAsset asset, ReviewVersion current,
                                                     Map<String, Long> openFeedbackByVersion,
                                                     java.time.LocalDateTime teamApprovedAt,
                                                     int openFeedbackAllVersions) {
        boolean playable = current != null && isPlayable(current);
        return TaskMediaSummaryResponse.Output.builder()
                .assetId(asset.getId())
                .name(asset.getName())
                .mediaKind(asset.getMediaKind() == null ? null : asset.getMediaKind().name())
                .versionNumber(current == null ? null : current.getVersionNumber())
                .playbackId(playable ? current.getMuxPlaybackId() : null)
                .thumbnailToken(playable
                        ? tokenIssuer.issue(current.getMuxPlaybackId(), MuxPlaybackTokenIssuer.Audience.THUMBNAIL) : null)
                .durationMs(playable ? current.getDurationMs() : null)
                .openFeedbackCount(current == null ? 0 : openFeedbackByVersion.getOrDefault(current.getId(), 0L).intValue())
                .openFeedbackAllVersions(openFeedbackAllVersions)
                .statusId(current == null ? null : asset.getStatusId())
                .reviewState(current == null || current.getReviewState() == null ? null : current.getReviewState().name())
                .width(current == null ? null : current.getWidth())
                .height(current == null ? null : current.getHeight())
                .teamApprovedAt(teamApprovedAt)
                .build();
    }

    /** Same test as the explorer's tiles: a READY video with a Mux playback id. */
    private static boolean isPlayable(ReviewVersion v) {
        return v.getMediaKind() == ReviewMediaKind.VIDEO
                && v.getPipelineStatus() == ReviewPipelineStatus.READY
                && v.getMuxPlaybackId() != null;
    }
}
