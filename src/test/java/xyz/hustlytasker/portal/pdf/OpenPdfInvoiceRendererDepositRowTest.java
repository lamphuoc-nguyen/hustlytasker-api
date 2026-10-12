package xyz.hustlytasker.portal.pdf;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R1 review (2026-10-09) — since VQ-01 the saved {@code totalDue} is the subtotal minus the deposit actually taken, so
 * the invoice must explain the gap: a "Less Deposit" row between Subtotal and Total Due, the same row the legacy app's
 * invoice printed, and only when there is a deposit. No deposit (or a legacy row whose totalDue equals its subtotal) keeps
 * the old two-line layout; there is never a tax row (A13).
 */
class OpenPdfInvoiceRendererDepositRowTest {

    private final OpenPdfInvoiceRenderer renderer = new OpenPdfInvoiceRenderer();

    private static InvoicePdfData invoice(String subtotal, String totalDue) {
        return InvoicePdfData.builder()
                .issuerName("Lumen Agency")
                .invoiceNumber("INV-2026-TEST0001")
                .issueDate(LocalDateTime.of(2026, 10, 9, 10, 0))
                .subtotal(new BigDecimal(subtotal))
                .totalDue(new BigDecimal(totalDue))
                .currency("USD")
                .items(List.of(InvoicePdfItem.builder().description("Edit A").quantity(1)
                        .unitPrice(new BigDecimal(subtotal)).amount(new BigDecimal(subtotal)).build()))
                .build();
    }

    private String text(InvoicePdfData data) throws Exception {
        return new PdfTextExtractor(new PdfReader(renderer.render(data))).getTextFromPage(1);
    }

    @Test
    void depositInvoice_printsLessDepositBetweenSubtotalAndTotalDue() throws Exception {
        String text = text(invoice("300", "250"));

        assertThat(text).contains("Subtotal", "USD300.00", "Less Deposit", "-USD50.00", "Total Due", "USD250.00");
        assertThat(text.indexOf("Subtotal")).isLessThan(text.indexOf("Less Deposit"));
        assertThat(text.indexOf("Less Deposit")).isLessThan(text.indexOf("Total Due"));
        assertThat(text).doesNotContain("Tax");
    }

    @Test
    void noDeposit_keepsTheTwoLineTotals() throws Exception {
        String text = text(invoice("300", "300"));

        assertThat(text).contains("Subtotal", "Total Due", "USD300.00");
        assertThat(text).doesNotContain("Less Deposit").doesNotContain("Tax");
    }

    @Test
    void depositApplied_isSubtotalMinusTotalDue_roundedToCents_neverNegative() {
        assertThat(OpenPdfInvoiceRenderer.depositApplied(new BigDecimal("300"), new BigDecimal("250")))
                .isEqualByComparingTo("50");
        assertThat(OpenPdfInvoiceRenderer.depositApplied(new BigDecimal("120"), BigDecimal.ZERO))
                .isEqualByComparingTo("120");
        assertThat(OpenPdfInvoiceRenderer.depositApplied(new BigDecimal("300"), new BigDecimal("300")))
                .isEqualByComparingTo("0");
        assertThat(OpenPdfInvoiceRenderer.depositApplied(new BigDecimal("33.334"), new BigDecimal("33.333")))
                .isEqualByComparingTo("0");
        assertThat(OpenPdfInvoiceRenderer.depositApplied(new BigDecimal("10"), new BigDecimal("12")))
                .isEqualByComparingTo("0");
        assertThat(OpenPdfInvoiceRenderer.depositApplied(null, new BigDecimal("12"))).isEqualByComparingTo("0");
        assertThat(OpenPdfInvoiceRenderer.depositApplied(new BigDecimal("12"), null)).isEqualByComparingTo("0");
    }
}
