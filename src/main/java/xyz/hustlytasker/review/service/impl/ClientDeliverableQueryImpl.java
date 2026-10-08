package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.MuxPlaybackTokenIssuer;
import xyz.hustlytasker.review.portal.ClientDeliverableQuery;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;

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

    @Override
    @Transactional(readOnly = true)
    public Map<String, DeliverablePreview> previews(Collection<String> workspaceIds, Collection<String> taskIds) {
        if (workspaceIds.isEmpty() || taskIds.isEmpty()) {
            return Map.of();
        }
        List<ReviewAsset> assets = assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(workspaceIds, taskIds);
        Map<String, ReviewVersion> currentById = versionRepository.findAllById(assets.stream()
                        .map(ReviewAsset::getCurrentVersionId).filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));

        // The task's latest output is the one the client was sent (a new upload during client review revokes the link
        // and takes the task off the client's side until it is sent again).
        Map<String, ReviewAsset> latestByTask = new HashMap<>();
        assets.stream()
                .filter(a -> currentById.containsKey(a.getCurrentVersionId()))
                .sorted(Comparator.comparing(ReviewAsset::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .forEach(a -> latestByTask.put(a.getTaskId(), a));

        Map<String, DeliverablePreview> out = new HashMap<>();
        latestByTask.forEach((taskId, asset) -> {
            ReviewVersion v = currentById.get(asset.getCurrentVersionId());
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
}
