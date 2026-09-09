package xyz.hustlytasker.billing.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;

/**
 * §3.2: chọn gói → tạo phiên checkout ở cổng → redirect. {@code extraSeats} ngoài {@code seatsIncluded}, trần cứng
 * kiểm ở service theo {@code Plan.seatCap} (không hard-code ở đây vì trần khác nhau theo gói).
 */
public record CheckoutRequest(
        @NotNull PlanCode planCode,
        @NotNull BillingInterval billingInterval,
        @Min(0) @Max(100) Integer extraSeats
) {
    public int extraSeatsOrZero() {
        return extraSeats == null ? 0 : extraSeats;
    }
}
