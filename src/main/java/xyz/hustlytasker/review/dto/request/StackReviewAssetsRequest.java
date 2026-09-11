package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV H5 — {@code POST /api/v1/review/assets/{id}/stack}: gộp {@code sourceAssetId} vào asset trên path. {@code expectedRowVersion}
 * là của ĐÍCH (bản client đang xem); vắng = bản vừa đọc dưới khoá.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StackReviewAssetsRequest {

    @NotBlank(message = "sourceAssetId không được để trống")
    private String sourceAssetId;

    private Integer expectedRowVersion;
}
