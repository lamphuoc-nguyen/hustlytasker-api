package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Body of {@code PUT /api/v1/workspaces/{workspaceId}/payroll/members/{userId}/payout-currency} (V65). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdatePayoutCurrencyRequest {

    /** A {@code common.fx.BillingCurrency} code — VND, USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP or CNY. */
    @NotBlank(message = "currency không được để trống")
    private String currency;
}
