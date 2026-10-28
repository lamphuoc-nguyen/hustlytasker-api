package xyz.hustlytasker.payroll.util;

import xyz.hustlytasker.common.fx.BillingCurrency;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Payout currencies (V65): payroll counts dong; a member paid in another currency sees and is paid amounts in it,
 * converted from the dong total at the rate of the day (Q4=B).
 *
 * <p>Round B (2026-10-13): {@code taskPay} (the pay per agreed currency, over the removed
 * {@code TaskRepository.sumPayByAssigneeIdAndCurrencyForStatuses[InPeriod]}) is gone — it had no caller since Q4=B.
 */
public final class PayoutMoney {

    private PayoutMoney() {
    }

    /** A stored or requested code; anything unknown is dong, which is what a member without a choice is paid in. */
    public static BillingCurrency currencyOf(String code) {
        return BillingCurrency.of(code).orElse(BillingCurrency.VND);
    }

    /** Dong has no cents; every other currency is kept to two places. */
    public static BigDecimal round(BigDecimal amount, BillingCurrency currency) {
        return amount.setScale(currency == BillingCurrency.VND ? 0 : 2, RoundingMode.HALF_UP);
    }

    /** {@code vnd} dong in {@code currency}, at {@code vndPerUnit}. */
    public static BigDecimal fromVnd(BigDecimal vnd, BillingCurrency currency, BigDecimal vndPerUnit) {
        if (currency == BillingCurrency.VND) {
            return round(vnd, currency);
        }
        return round(vnd.divide(vndPerUnit, 10, RoundingMode.HALF_UP), currency);
    }
}
