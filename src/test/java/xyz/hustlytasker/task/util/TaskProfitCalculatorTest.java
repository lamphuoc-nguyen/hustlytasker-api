package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

// F14_FINANCE_INVOICE_CHECKLIST.md D7 — pins the exact profitVND formula given by product:
// revenueVND = jobPriceUSD * (exchangeRate ?: DEFAULT_EXCHANGE_RATE); wageVND falls back to the legacy
// `value` column when wageVND itself is null; profitVND = revenueVND - wageVND.
class TaskProfitCalculatorTest {

    @Test
    void calculate_usesWageVNDWhenPresent() {
        BigDecimal result = TaskProfitCalculator.calculate(
                new BigDecimal("50"), new BigDecimal("25000"), new BigDecimal("500000"), new BigDecimal("999999"));

        // 50 * 25000 - 500000 = 750000
        assertEquals(0, new BigDecimal("750000").compareTo(result));
    }

    @Test
    void calculate_fallsBackToLegacyValueWhenWageVNDIsNull() {
        BigDecimal result = TaskProfitCalculator.calculate(
                new BigDecimal("50"), new BigDecimal("25000"), null, new BigDecimal("300000"));

        // 50 * 25000 - 300000 = 950000, legacy `value` stands in for a null wageVND
        assertEquals(0, new BigDecimal("950000").compareTo(result));
    }

    @Test
    void calculate_treatsNullWageAndNullLegacyValueAsZero() {
        BigDecimal result = TaskProfitCalculator.calculate(
                new BigDecimal("50"), new BigDecimal("25000"), null, null);

        assertEquals(0, new BigDecimal("1250000").compareTo(result));
    }

    @Test
    void calculate_fallsBackToDefaultExchangeRateWhenNull() {
        BigDecimal result = TaskProfitCalculator.calculate(
                new BigDecimal("10"), null, BigDecimal.ZERO, BigDecimal.ZERO);

        assertEquals(0, TaskProfitCalculator.DEFAULT_EXCHANGE_RATE.multiply(new BigDecimal("10")).compareTo(result));
    }

    @Test
    void calculate_treatsNullJobPriceUSDAsZero() {
        BigDecimal result = TaskProfitCalculator.calculate(
                null, new BigDecimal("25000"), new BigDecimal("100"), null);

        assertEquals(0, new BigDecimal("-100").compareTo(result));
    }

    @Test
    void calculate_canBeNegativeWhenWageExceedsRevenue() {
        BigDecimal result = TaskProfitCalculator.calculate(
                new BigDecimal("1"), new BigDecimal("25000"), new BigDecimal("100000"), null);

        // 1 * 25000 - 100000 = -75000, a loss-making task is not clamped to zero — nothing in the
        // formula given by product calls for a floor.
        assertEquals(0, new BigDecimal("-75000").compareTo(result));
    }
}
