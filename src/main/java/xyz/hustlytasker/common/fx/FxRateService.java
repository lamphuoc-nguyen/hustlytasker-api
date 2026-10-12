package xyz.hustlytasker.common.fx;

import java.math.BigDecimal;

/** Exchange rates to VND — live from a public rate feed, cached, with a built-in fallback table. */
public interface FxRateService {

    /** The current table (cached; never throws — falls back when the feeds are down). */
    FxRates current();

    /** Shortcut: VND per US dollar right now. */
    default BigDecimal usdToVnd() {
        return current().vnd(BillingCurrency.USD);
    }
}
