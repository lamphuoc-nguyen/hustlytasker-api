package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

import java.time.LocalDateTime;
import java.util.List;

/**
 * RV H7 ({@code Q-RV-17}) — {@code GET /api/v1/review/folders/{id}/manifest}: danh sách URL GET ký sẵn để client tự tải cả thư
 * mục, KHÔNG zip qua VPS (hệ cũ stream zip từng OOM trên file 964MB). Mỗi tệp là head READY của một asset sống nằm trong cây con
 * sống. ⚠️ URL hết hạn ở {@code expiresAt} (15 phút) — client gặp 403 thì gọi lại manifest.
 *
 * @param folderId   {@code null} khi gọi {@code root} cho workspace chưa từng upload (manifest rỗng)
 * @param files      sắp theo đường dẫn thư mục rồi tên
 */
@Builder
public record ReviewFolderManifestResponse(
        String folderId,
        String folderName,
        int fileCount,
        long totalBytes,
        LocalDateTime expiresAt,
        List<File> files
) {

    /**
     * @param relPath đường dẫn tương đối DƯỚI thư mục được yêu cầu, "/" phân cách; mỗi segment đã thay {@code / \ : * ? " < > |} và
     *                ký tự điều khiển bằng {@code _}, trùng tên (không phân biệt hoa thường) ⇒ " (n)" trước đuôi
     * @param url     GET ký 900s, {@code Content-Disposition: attachment} mang segment cuối của {@code relPath}
     */
    @Builder
    public record File(String versionId, String assetId, String relPath, Long sizeBytes, String mimeType, String url) {
    }
}
