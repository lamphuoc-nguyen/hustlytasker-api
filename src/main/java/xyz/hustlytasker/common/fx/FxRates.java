package xyz.hustlytasker.common.fx;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * VND per one unit of each {@link BillingCurrency}, as of {@code asOf}. {@code live} is false when every rate source
 * failed and the table is the built-in fallback.
 */
public record FxRates(Map<BillingCurrency, BigDecimal> vndPerUnit, Instant asOf, boolean live) {

    public BigDecimal vnd(BillingCurrency currency) {
        BigDecimal rate = vndPerUnit.get(currency);
        return rate != null ? rate : currency.fallbackVnd();
    }
}
