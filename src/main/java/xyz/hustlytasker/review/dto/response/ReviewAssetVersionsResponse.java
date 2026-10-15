package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;

import java.time.LocalDateTime;
import java.util.List;

/**
 * RV H3 — {@code GET /api/v1/review/assets/{id}/versions}: asset + mọi version SỐNG (kể cả đang upload / FAILED), số lớn trước.
 * {@code current} = version là head của asset. Không URL ký nào (G quy ước 8): video READY có {@code playbackId} +
 * {@code thumbnailToken}; ảnh xem qua {@code view-url}, tải qua {@code download-url}.
 */
@Builder
public record ReviewAssetVersionsResponse(ReviewExplorerAssetResponse asset, List<Item> versions) {

    @Builder
    public record Item(
            String id,
            Integer versionNumber,
            String fileName,
            String mimeType,
            Long sizeBytes,
            ReviewPipelineStatus pipelineStatus,
            ReviewState reviewState,
            Integer durationMs,
            Integer width,
            Integer height,
            // Video-review R6 (spec §3.7): the frame rate Mux reported (null until READY / for images and PDFs) — the
            // review page nudges a range by one frame and shows HH:MM:SS:FF with it; no frame-exact promise.
            Integer fpsNumerator,
            Integer fpsDenominator,
            String uploaderId,
            Integer commentCount,
            LocalDateTime createdAt,
            LocalDateTime readyAt,
            boolean current,
            String playbackId,
            String thumbnailToken
    ) {
    }
}
