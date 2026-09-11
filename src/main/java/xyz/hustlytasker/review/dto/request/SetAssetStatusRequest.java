package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV C3 — body của {@code PUT /api/v1/review/assets/{assetId}/status} (class diagram F07 {@code setAssetStatus}).
 *
 * <p>{@code statusId = null} là "Bỏ trạng thái". Giá trị phải là một status Task hợp lệ
 * ({@code TaskStatusCatalog.VALID}) — kiểm ở service để trả đúng mã 1291 thay vì 400 chung chung.
 * {@code expectedRowVersion} tuỳ chọn: có thì CAS, không thì last-write-wins.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetAssetStatusRequest {

    @Size(min = 1, max = 120, message = "Trạng thái không hợp lệ")
    private String statusId;

    @PositiveOrZero
    private Integer expectedRowVersion;
}
