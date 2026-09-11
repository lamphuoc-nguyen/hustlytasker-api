package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;

import java.time.LocalDateTime;

/**
 * RV G4 — một asset trong danh sách con. {@code rowVersion} là thứ client gửi lại làm {@code expectedRowVersion} khi di chuyển.
 * {@code versionCount}/{@code commentCountTotal} đếm trên version SỐNG. Không URL ký nào: video READY có {@code playbackId} +
 * {@code thumbnailToken}; muốn xem thì gọi vé playback / {@code view-url} như trang review.
 */
@Builder
public record ReviewExplorerAssetResponse(
        String id,
        String workspaceId,
        String folderId,
        String taskId,
        String clientId,
        ReviewMediaKind mediaKind,
        String name,
        String statusId,
        String currentVersionId,
        long versionCount,
        long commentCountTotal,
        String createdById,
        LocalDateTime createdAt,
        int rowVersion,
        CurrentVersion currentVersion
) {

    @Builder
    public record CurrentVersion(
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
            String uploaderId,
            Integer commentCount,
            LocalDateTime readyAt,
            String playbackId,
            String thumbnailToken
    ) {
    }
}
