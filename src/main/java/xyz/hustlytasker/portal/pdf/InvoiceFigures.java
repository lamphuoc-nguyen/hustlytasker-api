package xyz.hustlytasker.portal.pdf;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Set;

/**
 * Invoice editor (2026-10-17, V99) — the two figure rules every surface of an issued invoice must apply the same way: the
 * finance editor that computes it ({@code finance.service.impl.InvoiceSheet}), the PDF ({@link OpenPdfInvoiceRenderer}), the
 * client portal ({@code PortalInvoiceServiceImpl}) and the admin's invoice list ({@code InvoiceServiceImpl.toResponse}).
 * One class, so they can never disagree.
 */
public final class InvoiceFigures {

    /** Figures are cents unless the currency has no minor unit. */
    public static final int DEFAULT_SCALE = 2;

    /**
     * The dong has no minor unit in practice (FE {@code lib/currency.ts} formats it without decimals). Matched on the ISO code
     * and on the symbols an agency types into a billing profile's free-text currency.
     */
    private static final Set<String> ZERO_DECIMAL = Set.of("VND", "₫", "Đ", "VNĐ");

    private InvoiceFigures() {
    }

    /**
     * The number of decimals money is rounded to for {@code currency} (the symbol or code printed before each figure):
     * 0 for the dong ({@code VND}, {@code ₫}, {@code đ}, {@code VNĐ}), {@value #DEFAULT_SCALE} for everything else —
     * including a blank currency.
     */
    public static int scaleOf(String currency) {
        if (currency == null || currency.isBlank()) {
            return DEFAULT_SCALE;
        }
        return isDong(currency) ? 0 : DEFAULT_SCALE;
    }

    /** The dong, however it was written ({@code VND}, {@code ₫}, {@code đ}, {@code VNĐ}); false for a blank currency. */
    public static boolean isDong(String currency) {
        return currency != null && !currency.isBlank()
                && ZERO_DECIMAL.contains(currency.trim().toUpperCase(Locale.ROOT));
    }

    /** What a dong figure prints with (owner decision 2026-10-20): "đ" after the amount, as the rest of the app writes it. */
    public static final String DONG_SIGN = "đ";

    /**
     * QA S5 (BUG-S5-021) — what a figure prints with when the invoice froze no currency at all: the dollar sign, because
     * USD is the currency every other surface already assumes for a blank one (FE {@code billingCurrency(null)},
     * {@code chromeCurrencyCode}, {@code formatInvoiceTotal}). A billing profile with an empty Currency used to leave the
     * sheet, the PDF and the portal printing bare numbers ("50.00", "400.13") while the action bar beside them said
     * "$150" — and picking USD by hand changed nothing, since USD is also what the blank profile resolves to, so the
     * override was never sent. Only the text changes; the amounts and the scale are untouched.
     */
    public static final String DEFAULT_SIGN = "$";

    /**
     * One figure as the invoice prints it (the PDF; the editor's paper and the portal format it the same way).
     * <ul>
     *   <li>The dong (owner decision 2026-10-20): whole units HALF_UP, grouped with dots, then a space and "đ" — the format
     *       the app's Salary page uses ({@code FE lib/format-money.ts formatVnd}, vi-VN): {@code 1.500.000 đ}. The stored
     *       currency is untouched (still {@code VND}, or the symbol an older invoice froze).</li>
     *   <li>Every other currency, unchanged: the currency printed before the amount, 2 decimals, no grouping
     *       ({@code USD1069.20}, {@code $45.00}); {@link #DEFAULT_SIGN} when the invoice froze no currency (BUG-S5-021).</li>
     * </ul>
     * A negative figure starts with "-". Null prints nothing.
     */
    public static String formatAmount(String currency, BigDecimal v) {
        if (v == null) {
            return "";
        }
        if (isDong(currency)) {
            BigDecimal whole = v.setScale(0, RoundingMode.HALF_UP);
            String digits = whole.abs().toPlainString();
            StringBuilder grouped = new StringBuilder();
            for (int i = 0; i < digits.length(); i++) {
                if (i > 0 && (digits.length() - i) % 3 == 0) {
                    grouped.append('.');
                }
                grouped.append(digits.charAt(i));
            }
            return (whole.signum() < 0 ? "-" : "") + grouped + " " + DONG_SIGN;
        }
        String n = v.setScale(DEFAULT_SCALE, RoundingMode.HALF_UP).toPlainString();
        return (currency == null || currency.isBlank()) ? DEFAULT_SIGN + n : currency + n;
    }

    /**
     * The "Less Deposit" figure the sheet prints — the PDF and the portal both show exactly this.
     * <ul>
     *   <li>the deposit recorded at issue ({@code recorded}, {@code Invoice.clientDepositDeducted}) when the printed figures
     *       add up with it: {@code subtotal − discount + tax − recorded = totalDue} to the cent — every invoice issued since
     *       QA R1 VQ-01, the editor's included;</li>
     *   <li>otherwise (nothing recorded, or a pre-VQ-01 row whose total due ignores the deposit it took) the gap between the
     *       printed figures, {@code max(0, subtotal − discount + tax − totalDue)} — without discount or tax that is
     *       {@code subtotal − totalDue}, the rule every invoice printed by until V99.</li>
     * </ul>
     * Never negative, rounded HALF_UP to cents; 0 = no deposit row.
     */
    public static BigDecimal printedDeposit(BigDecimal subtotal, BigDecimal discountAmount, BigDecimal taxAmount,
                                            BigDecimal recorded, BigDecimal totalDue) {
        if (subtotal == null || totalDue == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal payable = subtotal.subtract(zeroIfNull(discountAmount)).add(zeroIfNull(taxAmount));
        if (recorded != null && recorded.signum() >= 0
                && cents(payable.subtract(recorded)).compareTo(cents(totalDue)) == 0) {
            return cents(recorded);
        }
        BigDecimal gap = cents(payable.subtract(totalDue));
        return gap.signum() > 0 ? gap : BigDecimal.ZERO.setScale(DEFAULT_SCALE);
    }

    static BigDecimal cents(BigDecimal v) {
        return zeroIfNull(v).setScale(DEFAULT_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal zeroIfNull(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
