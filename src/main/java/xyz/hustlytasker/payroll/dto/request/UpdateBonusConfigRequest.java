package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/** Body của {@code PATCH /api/v1/profiles/{profileId}/bonus-config}. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateBonusConfigRequest {

    @NotNull(message = "top1Enabled không được để trống")
    private Boolean top1Enabled;

    @NotNull(message = "top1Percent không được để trống")
    @DecimalMin(value = "0", message = "top1Percent phải từ 0 đến 100")
    @DecimalMax(value = "100", message = "top1Percent phải từ 0 đến 100")
    private BigDecimal top1Percent;

    @NotNull(message = "top2Enabled không được để trống")
    private Boolean top2Enabled;

    @NotNull(message = "top2Percent không được để trống")
    @DecimalMin(value = "0", message = "top2Percent phải từ 0 đến 100")
    @DecimalMax(value = "100", message = "top2Percent phải từ 0 đến 100")
    private BigDecimal top2Percent;

    @NotNull(message = "top3Enabled không được để trống")
    private Boolean top3Enabled;

    @NotNull(message = "top3Percent không được để trống")
    @DecimalMin(value = "0", message = "top3Percent phải từ 0 đến 100")
    @DecimalMax(value = "100", message = "top3Percent phải từ 0 đến 100")
    private BigDecimal top3Percent;
}
