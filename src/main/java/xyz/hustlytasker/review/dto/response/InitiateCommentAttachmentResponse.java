package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** RV D6 — vé PUT cho một ảnh đính kèm. Client PUT lên {@code putUrl} rồi khai {@code attachmentId} khi tạo comment. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InitiateCommentAttachmentResponse {

    private String attachmentId;
    private String putUrl;
    /** Mime đã chuẩn hoá — client phải PUT với đúng {@code Content-Type} này và khai lại nó lúc tạo comment. */
    private String mimeType;
    private LocalDateTime expiresAt;
}
