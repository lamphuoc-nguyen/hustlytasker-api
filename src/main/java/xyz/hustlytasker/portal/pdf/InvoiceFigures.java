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
        String c = currency.trim().toUpperCase(Locale.ROOT);
        return ZERO_DECIMAL.contains(c) ? 0 : DEFAULT_SCALE;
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
