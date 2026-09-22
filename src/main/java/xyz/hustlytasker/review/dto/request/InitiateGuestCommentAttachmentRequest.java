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
 * RV E2 — body của {@code POST /api/v1/review/share/{slug}/comment-attachments/initiate}. Không có {@code workspaceId}: khách
 * không biết và không được biết nó — lấy từ chính link. Phiên khách lấy từ {@code X-Guest-Token} (bắt buộc có sẵn).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InitiateGuestCommentAttachmentRequest {

    @NotBlank
    @Size(max = 255)
    private String fileName;

    @NotBlank
    @Size(max = 100)
    private String mimeType;

    /** OC D7 (OPEN_ITEMS N30 (b)): {@code Long} + {@code @NotNull} thay {@code long} — cùng lý do {@code InitiateCommentAttachmentRequest}. */
    @NotNull
    @Positive
    private Long sizeBytes;
}
