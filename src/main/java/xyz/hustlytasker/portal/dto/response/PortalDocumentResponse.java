package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;

import java.time.LocalDateTime;

/**
 * F09 E3 {@code getDocumentsViaToken} — một {@code ReviewVersion} READY mà token với tới được.
 *
 * <p>Cắt ngắn cùng kỷ luật {@code PortalSnapshotResponse}: không {@code uploaderId}, không
 * {@code r2Key}/{@code muxAssetId}/{@code muxPlaybackId} (khoá lưu trữ nội bộ — khách tải qua
 * {@code /documents/download-links}, không tự dựng URL), không {@code pipelineStatus}/{@code reviewState}
 * thô (chỉ READY mới lọt vào danh sách này, nên trạng thái là hiển nhiên).
 */
@Builder
public record PortalDocumentResponse(
        String versionId,
        String assetId,
        /** Task (sinh từ yêu cầu của khách) mà asset thuộc về — trang Files gom file theo cột này. */
        String taskId,
        String fileName,
        Integer versionNumber,
        /** {@code true} nếu đây là bản mới nhất của asset — hữu ích khi {@code showAllVersions=true}
         * trả về nhiều bản của cùng một asset. */
        boolean currentVersion,
        ReviewMediaKind mediaKind,
        Long sizeBytes,
        String mimeType,
        LocalDateTime uploadedAt,
        /** Presigned GET 15 phút tới ảnh gốc — chỉ ảnh, chỉ bản hiện hành; video và bản cũ luôn {@code null}. */
        String previewUrl
) {
}
