package xyz.hustlytasker.review.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV H3 — {@code PATCH /api/v1/review/assets/{id}}. Cùng hợp đồng đổi tên thư mục G3: {@code name} không gắn
 * {@code @NotBlank} (service trim rồi trả đúng {@code 1315}), {@code expectedRowVersion} vắng = bản vừa đọc.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RenameReviewAssetRequest {

    private String name;

    private Integer expectedRowVersion;
}
