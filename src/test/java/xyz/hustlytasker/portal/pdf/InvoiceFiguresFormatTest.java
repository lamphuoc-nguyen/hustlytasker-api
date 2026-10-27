package xyz.hustlytasker.portal.pdf;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-10-20 — how one figure prints on the invoice: the dong as "1.500.000 đ" (the app's Salary format,
 * FE {@code formatVnd}), whatever way the stored currency writes the dong; every other currency exactly as before.
 */
class InvoiceFiguresFormatTest {

    @Test
    void theDong_printsWholeUnits_dotsEveryThree_andDongSignAfter() {
        assertThat(InvoiceFigures.formatAmount("VND", new BigDecimal("1500000"))).isEqualTo("1.500.000 đ");
        assertThat(InvoiceFigures.formatAmount("VND", new BigDecimal("1500000.000000"))).isEqualTo("1.500.000 đ");
        assertThat(InvoiceFigures.formatAmount("VND", new BigDecimal("1250000.5"))).isEqualTo("1.250.001 đ"); // HALF_UP
        assertThat(InvoiceFigures.formatAmount("VND", new BigDecimal("999"))).isEqualTo("999 đ");
        assertThat(InvoiceFigures.formatAmount("VND", new BigDecimal("1000"))).isEqualTo("1.000 đ");
        assertThat(InvoiceFigures.formatAmount("VND", BigDecimal.ZERO)).isEqualTo("0 đ");
        assertThat(InvoiceFigures.formatAmount("VND", new BigDecimal("123456789012"))).isEqualTo("123.456.789.012 đ");
        assertThat(InvoiceFigures.formatAmount("VND", new BigDecimal("-150000"))).isEqualTo("-150.000 đ");
        for (String dong : new String[]{"₫", "đ", "Đ", "VNĐ", " vnd ", "vnđ"}) {
            assertThat(InvoiceFigures.formatAmount(dong, new BigDecimal("45000"))).as(dong).isEqualTo("45.000 đ");
            assertThat(InvoiceFigures.isDong(dong)).as(dong).isTrue();
        }
        assertThat(InvoiceFigures.formatAmount("VND", null)).isEmpty();
    }

    /**
     * QA S5 (BUG-S5-021): an invoice issued from a billing profile with an empty Currency froze none, so the PDF, the
     * portal and the editor's paper printed bare numbers ("50.00", "400.13") while the editor's own action bar read
     * "$150" — and picking USD by hand changed nothing, USD being what a blank profile already resolves to. A blank
     * currency reads as USD here too, as it does everywhere else in the app.
     */
    @Test
    void noCurrencyAtAll_printsTheDollarSign() {
        assertThat(InvoiceFigures.formatAmount(null, new BigDecimal("1.005"))).isEqualTo("$1.01");
        assertThat(InvoiceFigures.formatAmount("", new BigDecimal("400.13"))).isEqualTo("$400.13");
        assertThat(InvoiceFigures.formatAmount("  ", new BigDecimal("7"))).isEqualTo("$7.00");
    }

    @Test
    void everyOtherCurrency_printsAsBefore() {
        assertThat(InvoiceFigures.formatAmount("USD", new BigDecimal("1069.2"))).isEqualTo("USD1069.20");
        assertThat(InvoiceFigures.formatAmount("$", new BigDecimal("45"))).isEqualTo("$45.00");
        assertThat(InvoiceFigures.formatAmount("€", new BigDecimal("1500000"))).isEqualTo("€1500000.00");
        for (String other : new String[]{"USD", "$", "VN", "", null}) {
            assertThat(InvoiceFigures.isDong(other)).as(String.valueOf(other)).isFalse();
        }
    }
}
