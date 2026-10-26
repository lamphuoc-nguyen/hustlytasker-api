package xyz.hustlytasker.task.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.task.entity.Task;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The one conversion of a task's price agreement — the client's price and the editor's pay, each in its own
 * {@link BillingCurrency} — into the columns every report and payroll read ({@code jobPriceUSD}, {@code exchangeRate},
 * {@code value = wageVND} in dong, {@code profitVND}). The Pricing cell ({@code PATCH /tasks/{id}/pricing}) and a create that
 * names currencies ({@code POST /workspaces/{ws}/tasks}, every row of {@code /tasks/batch}) both go through here, so a task
 * created with a price holds exactly what it would hold had the same price been set later in the cell. The caller never
 * sends a rate: the server's current one is used ({@code FxRateService}).
 */
public final class TaskPricingConversion {

    /** For a probe or a bare mock: every rate from {@link BillingCurrency#fallbackVnd} (FxRates.vnd falls back on a missing key). */
    public static final FxRates FALLBACK_RATES = new FxRates(Map.of(), Instant.EPOCH, false);

    private TaskPricingConversion() {
    }

    /** What the client pays and what the editor earns, each in its own currency; amounts at 2 dp (HALF_UP). */
    public record Agreement(BillingCurrency clientCurrency, BigDecimal clientPrice,
                            BillingCurrency editorCurrency, BigDecimal editorAmount) {
    }

    /** The columns {@code casUpdatePricing} writes ({@code value = wageVND = editorVND}). */
    public record Stored(BillingCurrency clientCurrency, BigDecimal clientPrice, BigDecimal jobPriceUSD,
                         BigDecimal exchangeRate, BillingCurrency editorCurrency, BigDecimal editorAmount,
                         BigDecimal editorVND, BigDecimal profitVND) {
    }

    /**
     * Request values over kept ones: a null currency or amount takes the kept one, else USD / VND / 0. An unknown code — a
     * blank one included — is {@code TASK_CURRENCY_UNSUPPORTED} (1511), the client side checked first.
     */
    public static Agreement agreement(String clientCurrency, BigDecimal clientPrice, String editorCurrency,
                                      BigDecimal editorAmount, String keptClientCurrency, BigDecimal keptClientPrice,
                                      String keptEditorCurrency, BigDecimal keptEditorAmount) {
        BillingCurrency client = BillingCurrency.of(clientCurrency != null ? clientCurrency
                        : keptClientCurrency != null ? keptClientCurrency : "USD")
                .orElseThrow(() -> new AppException(ErrorCode.TASK_CURRENCY_UNSUPPORTED));
        BillingCurrency editor = BillingCurrency.of(editorCurrency != null ? editorCurrency
                        : keptEditorCurrency != null ? keptEditorCurrency : "VND")
                .orElseThrow(() -> new AppException(ErrorCode.TASK_CURRENCY_UNSUPPORTED));
        BigDecimal price = (clientPrice != null ? clientPrice
                : keptClientPrice != null ? keptClientPrice : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        BigDecimal amount = (editorAmount != null ? editorAmount
                : keptEditorAmount != null ? keptEditorAmount : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        return new Agreement(client, price, editor, amount);
    }

    /**
     * The stored columns for {@code a}. {@code current == null} is a task being created: nothing to keep, so both sides convert
     * at the current rate. Otherwise an unchanged quote (same currency, same amount) keeps the USD figure and the rate it was
     * converted at, and an unchanged pay keeps its dong figure — re-converting at today's rate would move the price, the pay
     * and the profit without anyone touching them. Dong pay is taken as is (whole dong, HALF_UP). {@code rates.get()} is
     * called at most once.
     */
    public static Stored convert(Agreement a, Task current, Supplier<FxRates> rates) {
        FxRates fx = null;

        BigDecimal quoted = current == null ? null
                : current.getClientPrice() != null ? current.getClientPrice() : current.getJobPriceUSD();
        boolean sameQuote = current != null && a.clientCurrency().name().equals(current.getClientCurrency())
                && quoted != null && quoted.compareTo(a.clientPrice()) == 0;
        BigDecimal jobPriceUSD;
        BigDecimal exchangeRate;
        if (sameQuote) {
            jobPriceUSD = current.getJobPriceUSD();
            exchangeRate = current.getExchangeRate();
        } else {
            fx = rates.get();
            exchangeRate = fx.vnd(BillingCurrency.USD);
            jobPriceUSD = a.clientCurrency() == BillingCurrency.USD
                    ? a.clientPrice()
                    : a.clientPrice().multiply(fx.vnd(a.clientCurrency())).divide(exchangeRate, 2, RoundingMode.HALF_UP);
        }

        // The editor's pay in dong — what payroll counts (Task.value).
        BigDecimal agreed = current == null ? null
                : current.getEditorAmount() != null ? current.getEditorAmount()
                : (current.getWageVND() != null ? current.getWageVND() : current.getValue());
        boolean samePay = current != null && a.editorCurrency().name().equals(current.getEditorCurrency())
                && agreed != null && agreed.compareTo(a.editorAmount()) == 0;
        BigDecimal editorVND;
        if (a.editorCurrency() == BillingCurrency.VND) {
            editorVND = a.editorAmount().setScale(0, RoundingMode.HALF_UP);
        } else if (samePay && current.getWageVND() != null) {
            editorVND = current.getWageVND();
        } else {
            if (fx == null) {
                fx = rates.get();
            }
            editorVND = a.editorAmount().multiply(fx.vnd(a.editorCurrency())).setScale(0, RoundingMode.HALF_UP);
        }
        BigDecimal profitVND = TaskProfitCalculator.calculate(jobPriceUSD, exchangeRate, editorVND, editorVND);
        return new Stored(a.clientCurrency(), a.clientPrice(), jobPriceUSD, exchangeRate, a.editorCurrency(),
                a.editorAmount(), editorVND, profitVND);
    }
}
