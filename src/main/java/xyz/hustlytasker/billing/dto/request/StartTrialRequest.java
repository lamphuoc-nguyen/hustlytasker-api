package xyz.hustlytasker.billing.dto.request;

import jakarta.validation.constraints.NotNull;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;

/** D3.1: dùng thử TRÊN gói đã chọn, không thẻ (D3.2). {@code billingInterval} chỉ là ý định, tính tiền sau khi thử. */
public record StartTrialRequest(
        @NotNull PlanCode planCode,
        @NotNull BillingInterval billingInterval
) {
}
