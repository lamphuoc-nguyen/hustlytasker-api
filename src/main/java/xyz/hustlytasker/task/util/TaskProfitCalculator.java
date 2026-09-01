package xyz.hustlytasker.task.util;

import java.math.BigDecimal;

// D7 (F14_FINANCE_INVOICE_CHECKLIST.md · Giai đoạn E): profitVND's formula, given by product because
// no F14 diagram computes it. revenueVND converts jobPriceUSD to VND using the task's own exchangeRate,
// falling back to DEFAULT_EXCHANGE_RATE when null (same fallback TaskServiceImpl already uses for the
// column itself). wageVND falls back to the legacy `value` column when wageVND itself is null — kept
// for backward-compat with rows predating the wageVND column. jobPriceUSD's non-negative constraint is
// enforced at the DTO layer (CreateTaskRequest/UpdateTaskRequest), not here.
public final class TaskProfitCalculator {

    public static final BigDecimal DEFAULT_EXCHANGE_RATE = new BigDecimal("25300");

    private TaskProfitCalculator() {
    }

    public static BigDecimal calculate(BigDecimal jobPriceUSD, BigDecimal exchangeRate, BigDecimal wageVND, BigDecimal legacyValue) {
        BigDecimal rate = exchangeRate != null ? exchangeRate : DEFAULT_EXCHANGE_RATE;
        BigDecimal price = jobPriceUSD != null ? jobPriceUSD : BigDecimal.ZERO;
        BigDecimal revenueVND = price.multiply(rate);
        BigDecimal wage = wageVND != null ? wageVND : (legacyValue != null ? legacyValue : BigDecimal.ZERO);
        return revenueVND.subtract(wage);
    }
}
