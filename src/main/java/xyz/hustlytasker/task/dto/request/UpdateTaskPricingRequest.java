package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * The task list's Pricing cell: what the client pays, in their currency, and what the editor earns, in VND. The server
 * converts the client price at the current rate — the caller never sends a rate.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateTaskPricingRequest {

    /** One of common.fx.BillingCurrency: USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP, CNY. */
    @NotBlank
    private String clientCurrency;

    @NotNull
    @DecimalMin("0")
    @Digits(integer = 12, fraction = 2)
    private BigDecimal clientPrice;

    @NotNull
    @DecimalMin("0")
    @Digits(integer = 15, fraction = 0)
    private BigDecimal editorVND;

    @NotNull
    private Integer version;
}
