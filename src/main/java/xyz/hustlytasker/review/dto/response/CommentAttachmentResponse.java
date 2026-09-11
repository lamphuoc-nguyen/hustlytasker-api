package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.CommentAttachment;

/**
 * RV D2 — một ảnh đính kèm trong {@link CommentResponse}. {@code url} là đường ỔN ĐỊNH của app
 * ({@code /api/v1/review/comment-attachments/{id}/raw} ⇒ 302 sang R2 ký ngắn hạn) — không nhúng URL ký sẵn vào danh sách,
 * vì client poll danh sách liên tục và mỗi lượt sẽ đổi URL ảnh.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CommentAttachmentResponse {

    private String id;
    private String fileName;
    private String mimeType;
    private Long sizeBytes;
    private Integer width;
    private Integer height;
    private String url;

    public static CommentAttachmentResponse fromEntity(CommentAttachment a, String rawPathPrefix) {
        return CommentAttachmentResponse.builder()
                .id(a.getId())
                .fileName(a.getFileName())
                .mimeType(a.getMimeType())
                .sizeBytes(a.getSizeBytes())
                .width(a.getWidth())
                .height(a.getHeight())
                .url(rawPathPrefix + a.getId() + "/raw")
                .build();
    }
}
