package xyz.hustlytasker.payroll.util;

import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.task.repository.TaskRepository.AssigneePayByCurrencyProjection;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Payout currencies (V65): payroll counts dong; a member paid in another currency sees and is paid amounts in it.
 * Tasks agreed in the member's own currency add up as agreed; everything else (other currencies, dong, bonuses) is
 * converted from its dong value at today's rate.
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

    /**
     * One member's task pay in {@code currency}. In dong it is just the dong total, exactly what payroll counted
     * before payout currencies; otherwise the tasks agreed in {@code currency} count their agreed amount.
     */
    public static BigDecimal taskPay(List<AssigneePayByCurrencyProjection> rows, BillingCurrency currency,
                                     BigDecimal vndPerUnit) {
        if (rows == null || rows.isEmpty()) {
            return round(BigDecimal.ZERO, currency);
        }
        if (currency == BillingCurrency.VND) {
            BigDecimal vnd = rows.stream().map(AssigneePayByCurrencyProjection::getTotalValue)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return round(vnd, currency);
        }
        BigDecimal agreed = BigDecimal.ZERO;
        BigDecimal toConvert = BigDecimal.ZERO;
        for (AssigneePayByCurrencyProjection row : rows) {
            if (currency.name().equals(row.getEditorCurrency())) {
                agreed = agreed.add(row.getTotalAmount());
                toConvert = toConvert.add(row.getValueWithoutAmount());
            } else {
                toConvert = toConvert.add(row.getTotalValue());
            }
        }
        BigDecimal converted = toConvert.signum() == 0
                ? BigDecimal.ZERO
                : toConvert.divide(vndPerUnit, 10, RoundingMode.HALF_UP);
        return round(agreed.add(converted), currency);
    }
}
