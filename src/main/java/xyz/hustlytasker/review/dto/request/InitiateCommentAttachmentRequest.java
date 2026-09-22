package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV D6 — body của {@code POST /api/v1/review/comment-attachments/initiate}. {@code workspaceId} là bắt buộc: khoá ghi theo
 * gói (F17) và key R2 đều cần nó, và lúc này chưa có comment nào để suy ra.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InitiateCommentAttachmentRequest {

    @NotBlank
    private String workspaceId;

    @NotBlank
    @Size(max = 255)
    private String fileName;

    @NotBlank
    @Size(max = 100)
    private String mimeType;

    /**
     * Client khai để chặn sớm; kích thước THẬT kiểm lại bằng HEAD R2 lúc gắn vào comment. OC D7 (OPEN_ITEMS N30 (b)): {@code Long}
     * + {@code @NotNull} thay {@code long} — trường vắng thành lỗi validation có tên trường, không phải 400 "không đọc được".
     */
    @NotNull
    @Positive
    private Long sizeBytes;
}
