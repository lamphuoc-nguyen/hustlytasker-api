package xyz.hustlytasker.payroll.util;

import java.math.BigDecimal;

/**
 * Payroll period round A — money as the payroll responses show it. Every amount column is {@code numeric(65,30)}, so a stored
 * 500000 comes back as {@code 500000.000…0} (30 places); responses strip the trailing zeros ({@code 500000},
 * {@code 61728.35}) and never use the exponent form. Comparisons always use {@code compareTo} on the raw values.
 */
public final class PayrollAmounts {

    private PayrollAmounts() {
    }

    /** {@code value} without trailing zeros and never in exponent form; null stays null. */
    public static BigDecimal clean(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    /** {@code a == b} as amounts ("20.00" equals "20"); false when either is null. */
    public static boolean same(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) == 0;
    }

    public static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
