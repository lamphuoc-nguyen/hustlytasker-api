package xyz.hustlytasker.common.fx;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Optional;

/**
 * The currencies a client can be billed in and an editor can be paid in (dong included, at 1). {@code fallbackVnd} is
 * an approximate VND value of one unit, used only when no live rate can be fetched — the live rate always wins. The {@code Task.clientCurrency} CHECK constraint
 * (V63/V64, and editorCurrency) lists the same codes; add one in every place.
 */
public enum BillingCurrency {
    VND("Vietnamese Dong", "₫", "1"),
    USD("US Dollar", "$", "26300"),
    AUD("Australian Dollar", "A$", "17200"),
    CAD("Canadian Dollar", "C$", "18800"),
    SGD("Singapore Dollar", "S$", "20300"),
    HKD("Hong Kong Dollar", "HK$", "3380"),
    NZD("New Zealand Dollar", "NZ$", "15200"),
    EUR("Euro", "€", "30500"),
    GBP("Pound Sterling", "£", "35200"),
    CNY("Chinese Yuan", "¥", "3690");

    private final String displayName;
    private final String symbol;
    private final BigDecimal fallbackVnd;

    BillingCurrency(String displayName, String symbol, String fallbackVnd) {
        this.displayName = displayName;
        this.symbol = symbol;
        this.fallbackVnd = new BigDecimal(fallbackVnd);
    }

    public String displayName() {
        return displayName;
    }

    public String symbol() {
        return symbol;
    }

    public BigDecimal fallbackVnd() {
        return fallbackVnd;
    }

    /** Case-insensitive lookup; empty for anything not billable here. */
    public static Optional<BillingCurrency> of(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(c -> c.name().equalsIgnoreCase(code.trim())).findFirst();
    }
}
