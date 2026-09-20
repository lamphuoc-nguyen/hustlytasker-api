package xyz.hustlytasker.review.service.impl;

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
    private final MuxPlaybackTokenIssuer tokenIssuer;

    @Override
    @Transactional(readOnly = true)
    public List<TaskMediaSummaryResponse> summarize(String callerUserId, String workspaceId, Collection<String> taskIds) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        Set<String> ids = taskIds == null ? Set.of() : taskIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (ids.size() > MAX_TASKS) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        if (ids.isEmpty()) {
            return List.of();
        }

        // Scoped to the workspace in the query itself — a foreign task id matches nothing.
        List<ReviewAsset> assets = assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(List.of(workspaceId), ids);
        Map<String, ReviewVersion> currentById = versionRepository.findAllById(assets.stream()
                        .map(ReviewAsset::getCurrentVersionId).filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));
        Map<String, Long> openFeedbackByVersion = new HashMap<>();
        if (!currentById.isEmpty()) {
            for (Object[] row : commentRepository.countOpenThreadsByVersionIdIn(currentById.keySet())) {
                openFeedbackByVersion.put((String) row[0], (Long) row[1]);
            }
        }

        Map<String, List<ReviewAsset>> byTask = new LinkedHashMap<>();
        assets.stream()
                // Oldest output first — the poster is the task's first deliverable, stable as more are added.
                .sorted(Comparator.comparing(ReviewAsset::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .forEach(a -> byTask.computeIfAbsent(a.getTaskId(), k -> new ArrayList<>()).add(a));

        List<TaskMediaSummaryResponse> out = new ArrayList<>();
        byTask.forEach((taskId, taskAssets) -> {
            List<TaskMediaSummaryResponse.Output> outputs = taskAssets.stream()
                    .map(asset -> toOutput(asset, currentById.get(asset.getCurrentVersionId()), openFeedbackByVersion))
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
                    .outputs(outputs)
                    .build());
        });
        return out;
    }

    private TaskMediaSummaryResponse.Output toOutput(ReviewAsset asset, ReviewVersion current,
                                                     Map<String, Long> openFeedbackByVersion) {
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
                .build();
    }

    /** Same test as the explorer's tiles: a READY video with a Mux playback id. */
    private static boolean isPlayable(ReviewVersion v) {
        return v.getMediaKind() == ReviewMediaKind.VIDEO
                && v.getPipelineStatus() == ReviewPipelineStatus.READY
                && v.getMuxPlaybackId() != null;
    }
}
