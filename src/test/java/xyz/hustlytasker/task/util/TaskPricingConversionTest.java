package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.task.entity.Task;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Bulk-create currency — the one conversion of a price agreement (client price and editor pay, each in its own currency) into
 * the stored money columns, shared by the Pricing cell ({@code updatePricing}, whose own behaviour {@code TaskPricingTest}
 * pins unmodified) and a create that names currencies ({@code current == null}: nothing to keep, both sides at today's rate).
 */
class TaskPricingConversionTest {

    private static final FxRates RATES = new FxRates(Map.of(
            BillingCurrency.USD, new BigDecimal("26000"),
            BillingCurrency.AUD, new BigDecimal("17000"),
            BillingCurrency.EUR, new BigDecimal("28000")), Instant.parse("2026-10-26T00:00:00Z"), true);

    /** Counts its reads, so "at most once" is checked. */
    private static final class CountingRates implements Supplier<FxRates> {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public FxRates get() {
            calls.incrementAndGet();
            return RATES;
        }
    }

    private static TaskPricingConversion.Agreement fresh(String clientCurrency, String clientPrice, String editorCurrency,
                                                         String editorAmount) {
        return TaskPricingConversion.agreement(clientCurrency, clientPrice == null ? null : new BigDecimal(clientPrice),
                editorCurrency, editorAmount == null ? null : new BigDecimal(editorAmount), "USD", null, "VND", null);
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void aFreshDollarPriceAndDongPayAreStoredAsIsAtTodaysRate() {
        TaskPricingConversion.Stored s = TaskPricingConversion.convert(fresh("USD", "120", "VND", "900000"), null,
                new CountingRates());

        assertEquals(BillingCurrency.USD, s.clientCurrency());
        assertEquals(new BigDecimal("120.00"), s.clientPrice());
        assertEquals(new BigDecimal("120.00"), s.jobPriceUSD());
        assertEquals(new BigDecimal("26000"), s.exchangeRate());
        assertEquals(BillingCurrency.VND, s.editorCurrency());
        assertEquals(new BigDecimal("900000.00"), s.editorAmount());
        assertEquals(new BigDecimal("900000"), s.editorVND());
        // 120 × 26000 − 900000
        assertMoney("2220000", s.profitVND());
    }

    @Test
    void anAustralianDollarPriceGoesThroughUsCents() {
        TaskPricingConversion.Stored s = TaskPricingConversion.convert(fresh("aud", "100", null, null), null,
                new CountingRates());

        // 100 AUD × 17000 / 26000 = 65.38 USD
        assertEquals(BillingCurrency.AUD, s.clientCurrency());
        assertEquals(new BigDecimal("100.00"), s.clientPrice());
        assertEquals(new BigDecimal("65.38"), s.jobPriceUSD());
        assertEquals(new BigDecimal("26000"), s.exchangeRate());
        assertMoney("1699880", s.profitVND());
    }

    @Test
    void aDongPriceIsConvertedToDollars() {
        TaskPricingConversion.Stored s = TaskPricingConversion.convert(fresh("VND", "2600000", null, null), null,
                new CountingRates());

        assertEquals(new BigDecimal("2600000.00"), s.clientPrice());
        assertEquals(new BigDecimal("100.00"), s.jobPriceUSD());
    }

    @Test
    void anEditorPaidInDollarsIsPaidItsDongEquivalent() {
        TaskPricingConversion.Stored s = TaskPricingConversion.convert(fresh(null, null, "USD", "40"), null,
                new CountingRates());

        assertEquals(BillingCurrency.USD, s.editorCurrency());
        assertEquals(new BigDecimal("40.00"), s.editorAmount());
        // 40 × 26000 — the figure payroll counts (value = wageVND)
        assertEquals(new BigDecimal("1040000"), s.editorVND());
        assertEquals(new BigDecimal("0.00"), s.jobPriceUSD());
        assertMoney("-1040000", s.profitVND());
    }

    @Test
    void dongPayIsWholeDongRoundedHalfUp() {
        assertEquals(new BigDecimal("1500001"),
                TaskPricingConversion.convert(fresh(null, null, "VND", "1500000.5"), null, new CountingRates()).editorVND());
        assertEquals(new BigDecimal("1500000"),
                TaskPricingConversion.convert(fresh(null, null, "VND", "1500000.49"), null, new CountingRates()).editorVND());
        // A foreign amount is held at 2 dp first, then converted and rounded: 12.345 EUR → 12.35 × 28000 = 345800 đ.
        assertEquals(new BigDecimal("345800"),
                TaskPricingConversion.convert(fresh(null, null, "EUR", "12.345"), null, new CountingRates()).editorVND());
    }

    @Test
    void absentValuesTakeTheKeptOnesElseUsdVndAndZero() {
        TaskPricingConversion.Agreement nothing = TaskPricingConversion.agreement(null, null, null, null, null, null, null,
                null);
        assertEquals(BillingCurrency.USD, nothing.clientCurrency());
        assertEquals(new BigDecimal("0.00"), nothing.clientPrice());
        assertEquals(BillingCurrency.VND, nothing.editorCurrency());
        assertEquals(new BigDecimal("0.00"), nothing.editorAmount());

        TaskPricingConversion.Agreement kept = TaskPricingConversion.agreement(null, null, null, null, "EUR",
                new BigDecimal("12.5"), "AUD", new BigDecimal("20"));
        assertEquals(BillingCurrency.EUR, kept.clientCurrency());
        assertEquals(new BigDecimal("12.50"), kept.clientPrice());
        assertEquals(BillingCurrency.AUD, kept.editorCurrency());
        assertEquals(new BigDecimal("20.00"), kept.editorAmount());

        TaskPricingConversion.Agreement sent = TaskPricingConversion.agreement("gbp", new BigDecimal("1"), "cny",
                new BigDecimal("2"), "EUR", new BigDecimal("12.5"), "AUD", new BigDecimal("20"));
        assertEquals(BillingCurrency.GBP, sent.clientCurrency());
        assertEquals(new BigDecimal("1.00"), sent.clientPrice());
        assertEquals(BillingCurrency.CNY, sent.editorCurrency());
        assertEquals(new BigDecimal("2.00"), sent.editorAmount());
    }

    @Test
    void anUnchangedQuoteAndPayKeepTheirRateAndDongFigureWithoutReadingRates() {
        Task task = Task.builder().clientCurrency("AUD").clientPrice(new BigDecimal("100")).jobPriceUSD(new BigDecimal("65.38"))
                .exchangeRate(new BigDecimal("25500")).editorCurrency("USD").editorAmount(new BigDecimal("40"))
                .wageVND(new BigDecimal("1000000")).value(new BigDecimal("1000000")).build();
        CountingRates rates = new CountingRates();

        TaskPricingConversion.Stored s = TaskPricingConversion.convert(TaskPricingConversion.agreement("AUD",
                new BigDecimal("100.00"), "USD", new BigDecimal("40"), null, null, null, null), task, rates);

        assertEquals(new BigDecimal("65.38"), s.jobPriceUSD());
        assertEquals(new BigDecimal("25500"), s.exchangeRate(), "the rate the quote was converted at");
        assertEquals(new BigDecimal("1000000"), s.editorVND(), "the dong figure the pay was converted to");
        assertEquals(0, rates.calls.get(), "nothing changed, nothing re-converted");
    }

    @Test
    void aChangedQuoteOrPayIsConvertedAtTodaysRateAndRatesAreReadAtMostOnce() {
        Task task = Task.builder().clientCurrency("AUD").clientPrice(new BigDecimal("100")).jobPriceUSD(new BigDecimal("65.38"))
                .exchangeRate(new BigDecimal("25500")).editorCurrency("USD").editorAmount(new BigDecimal("40"))
                .wageVND(new BigDecimal("1000000")).value(new BigDecimal("1000000")).build();
        CountingRates rates = new CountingRates();

        TaskPricingConversion.Stored s = TaskPricingConversion.convert(TaskPricingConversion.agreement("AUD",
                new BigDecimal("200"), "USD", new BigDecimal("50"), null, null, null, null), task, rates);

        assertEquals(new BigDecimal("130.77"), s.jobPriceUSD());
        assertEquals(new BigDecimal("26000"), s.exchangeRate());
        assertEquals(new BigDecimal("1300000"), s.editorVND());
        assertEquals(1, rates.calls.get());

        CountingRates fresh = new CountingRates();
        TaskPricingConversion.convert(fresh("EUR", "10", "AUD", "10"), null, fresh);
        assertEquals(1, fresh.calls.get(), "both sides converted, one read");
    }

    @Test
    void anUnknownOrBlankCurrencyIs1511() {
        for (String[] codes : new String[][]{{"JPY", null}, {null, "BTC"}, {"", null}, {null, "  "}}) {
            AppException ex = assertThrows(AppException.class, () -> TaskPricingConversion.agreement(codes[0],
                    BigDecimal.ONE, codes[1], BigDecimal.ONE, "USD", null, "VND", null));
            assertEquals(ErrorCode.TASK_CURRENCY_UNSUPPORTED, ex.getErrorCode());
            assertEquals(1511, ex.getErrorCode().getCode());
        }
    }

    @Test
    void theFallbackTableIsTheBuiltInRates() {
        TaskPricingConversion.Stored s = TaskPricingConversion.convert(fresh("EUR", "1", "VND", "0"), null,
                () -> TaskPricingConversion.FALLBACK_RATES);

        assertEquals(BillingCurrency.USD.fallbackVnd(), s.exchangeRate());
        // 1 EUR × 30500 / 26300 = 1.16 USD
        assertEquals(new BigDecimal("1.16"), s.jobPriceUSD());
    }
}
