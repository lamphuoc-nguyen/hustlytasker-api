package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.PositiveOrZero;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV G3 — {@code PATCH /api/v1/review/folders/{id}}. {@code expectedRowVersion} tuỳ chọn như C3/F4 (vắng = bản vừa nạp).
 * Wrapper {@code Integer} chứ không {@code int}: trường vắng bind thành null (N30 / {@code RV-24}).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RenameReviewFolderRequest {

    private String name;

    @PositiveOrZero(message = "expectedRowVersion không được âm")
    private Integer expectedRowVersion;
}
