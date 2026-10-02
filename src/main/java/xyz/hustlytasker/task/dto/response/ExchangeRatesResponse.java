package xyz.hustlytasker.task.dto.response;

import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRates;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/** The billable currencies, each with its VND rate — what the Pricing cell converts with. */
public record ExchangeRatesResponse(List<Rate> rates, Instant asOf, boolean live) {

    public record Rate(String code, String name, String symbol, BigDecimal vnd) {}

    public static ExchangeRatesResponse from(FxRates fx) {
        return new ExchangeRatesResponse(
                Arrays.stream(BillingCurrency.values())
                        .map(c -> new Rate(c.name(), c.displayName(), c.symbol(), fx.vnd(c)))
                        .toList(),
                fx.asOf(),
                fx.live());
    }
}
