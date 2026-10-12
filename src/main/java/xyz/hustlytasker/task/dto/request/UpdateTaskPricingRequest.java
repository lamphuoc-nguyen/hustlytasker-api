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
 * The task list's Pricing cell: what the client pays and what the editor earns, each in its own currency (any of
 * common.fx.BillingCurrency, dong included). The server converts both at the current rate — the caller never sends one.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateTaskPricingRequest {

    /** VND, USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP or CNY. */
    @NotBlank
    private String clientCurrency;

    @NotNull
    @DecimalMin("0")
    @Digits(integer = 15, fraction = 2)
    private BigDecimal clientPrice;

    /** Same list; dong when absent. */
    private String editorCurrency;

    @NotNull
    @DecimalMin("0")
    @Digits(integer = 15, fraction = 2)
    private BigDecimal editorAmount;

    @NotNull
    private Integer version;
}
