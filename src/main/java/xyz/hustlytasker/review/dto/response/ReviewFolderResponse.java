package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;

import java.time.LocalDateTime;
import java.util.List;

/**
 * RV G3/G4 — một thư mục như File Explorer hiển thị.
 *
 * <ul>
 *   <li>{@code origin} {@code AUTO} khi hệ thống tạo (gốc có {@code systemKey}, thư mục task có {@code taskId}), {@code MANUAL}
 *       khi người dùng tạo.</li>
 *   <li>{@code itemCount} = thư mục con sống + asset sống TRỰC TIẾP; {@code totalBytes} = byte version sống của CẢ cây con.
 *       Cả hai tính sống, không đọc cột counter của bảng (checklist G quy ước 2).</li>
 *   <li>{@code createdById} chứ không tên người — module review không đọc {@code user} (§4.3).</li>
 *   <li>{@code preview} chỉ có ở danh sách con, cho 60 thư mục đầu có ít nhất một asset có head; null = icon thư mục trơn.</li>
 * </ul>
 */
@Builder
public record ReviewFolderResponse(
        String id,
        String workspaceId,
        String parentId,
        String name,
        String origin,
        String taskId,
        long itemCount,
        long totalBytes,
        String createdById,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        int rowVersion,
        Preview preview
) {

    @Builder
    public record Preview(List<Tile> tiles, long more) {
    }

    /**
     * {@code playbackId} + {@code thumbnailToken} (aud {@code t}) chỉ có cho video READY — cùng cặp {@code PlaybackTicketResponse}
     * phát, client tự ghép URL ảnh đại diện Mux. Ảnh không có poster (F06 A7 không sinh thumbnail cho ảnh).
     */
    @Builder
    public record Tile(ReviewMediaKind kind, String playbackId, String thumbnailToken) {
    }
}
