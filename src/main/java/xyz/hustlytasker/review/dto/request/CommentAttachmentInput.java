package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV D3 — một ảnh đính kèm khai trong body tạo comment. {@code attachmentId} là id mà
 * {@code POST /api/v1/review/comment-attachments/initiate} đã phát; {@code fileName}/{@code mimeType} phải đúng thứ đã đưa
 * cho {@code initiate} vì key R2 được dựng lại từ chúng (và người gọi) — sai một chữ là HEAD không thấy object ⇒ 1297.
 * Kích thước thật lấy từ HEAD R2, không tin client.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CommentAttachmentInput {

    @NotBlank
    @Size(max = 64)
    private String attachmentId;

    @NotBlank
    @Size(max = 255)
    private String fileName;

    @NotBlank
    @Size(max = 100)
    private String mimeType;

    @Positive
    private Integer width;

    @Positive
    private Integer height;
}
