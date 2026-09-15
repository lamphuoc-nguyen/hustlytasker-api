package xyz.hustlytasker.task.pricing;

import java.math.BigDecimal;

/** AF G3 — kết quả của {@link PricingEngine}: USD scale 2, VND scale 0 ({@code HALF_UP}), cả hai {@code ≥ 0}. */
public record PriceQuote(BigDecimal priceUSD, BigDecimal wageVND) {
}
