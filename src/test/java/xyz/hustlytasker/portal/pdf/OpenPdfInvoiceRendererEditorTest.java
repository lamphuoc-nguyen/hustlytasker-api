package xyz.hustlytasker.portal.pdf;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Invoice editor (V99) — the sheet prints every field the admin edited: title, issuer and BILL TO blocks, due-date label,
 * PO / reference, per-line discount column, discount and tax rows, the deposit actually recorded, notes, terms and the
 * payment link. A sheet without those fields prints exactly as before V99 (no tax row, no discount row, "INVOICE").
 */
class OpenPdfInvoiceRendererEditorTest {

    private final OpenPdfInvoiceRenderer renderer = new OpenPdfInvoiceRenderer();

    private static InvoicePdfData.InvoicePdfDataBuilder base() {
        return InvoicePdfData.builder()
                .issuerName("Lumen Agency")
                .invoiceNumber("INV-2026-ED1T0R01")
                .issueDate(LocalDateTime.of(2026, 10, 17, 10, 0))
                .dueDate(LocalDateTime.of(2026, 11, 16, 0, 0))
                .currency("USD")
                .billing(PortalBillingInfo.builder().beneficiaryName("LUMEN LLC").bankName("First Bank")
                        .accountNumber("123456").swiftCode("FRSTUS33").build());
    }

    private String text(InvoicePdfData data) throws Exception {
        return new PdfTextExtractor(new PdfReader(renderer.render(data))).getTextFromPage(1);
    }

    @Test
    void anEditedSheet_printsEveryFieldInTheRealLayoutOrder() throws Exception {
        InvoicePdfData data = base()
                .title("TAX INVOICE")
                .issuerAddress("12 Studio Lane\nAustin, TX")
                .issuerEmail("billing@lumen.agency")
                .billTo(new IssuedClientSnapshot("Northwind Traders", "1 Harbour St\nSydney", "ap@northwind.example"))
                .dueDateLabel("Payment due")
                .poReference("PO-4471")
                .subtotal(new BigDecimal("1000"))
                .discountPercent(new BigDecimal("10"))
                .discountAmount(new BigDecimal("100"))
                .taxPercent(new BigDecimal("7.5"))
                .taxAmount(new BigDecimal("67.50"))
                .depositApplied(new BigDecimal("200"))
                .totalDue(new BigDecimal("767.50"))
                .notes("Thank you for your business.")
                .terms("Net 30. Late payments bear 2% interest.")
                .paymentLink("https://pay.lumen.agency/inv/4471")
                .items(List.of(
                        InvoicePdfItem.builder().description("Launch film edit").quantity(1).unitPrice(new BigDecimal("900"))
                                .discountPercent(new BigDecimal("10")).amount(new BigDecimal("810")).build(),
                        InvoicePdfItem.builder().description("Rush fee").quantity(2).unitPrice(new BigDecimal("95"))
                                .amount(new BigDecimal("190")).build()))
                .build();

        String text = text(data);

        assertThat(text).contains("TAX INVOICE").doesNotContain("INVOICE\nINVOICE");
        assertThat(text).contains("Lumen Agency", "12 Studio Lane", "Austin, TX", "billing@lumen.agency");
        assertThat(text).contains("BILL TO", "Northwind Traders", "1 Harbour St", "Sydney", "ap@northwind.example");
        assertThat(text).contains("PAYMENT DUE", "16/11/2026", "PO / REF", "PO-4471").doesNotContain("DUE DATE");
        assertThat(text).contains("DISC.", "10%", "Launch film edit", "USD810.00", "Rush fee", "USD190.00");
        assertThat(text).contains("Subtotal", "USD1000.00", "Discount (10%)", "-USD100.00", "Tax (7.5%)", "USD67.50",
                "Less Deposit", "-USD200.00", "Total Due", "USD767.50");
        assertThat(text.indexOf("Subtotal")).isLessThan(text.indexOf("Discount (10%)"));
        assertThat(text.indexOf("Discount (10%)")).isLessThan(text.indexOf("Tax (7.5%)"));
        assertThat(text.indexOf("Tax (7.5%)")).isLessThan(text.indexOf("Less Deposit"));
        assertThat(text.indexOf("Less Deposit")).isLessThan(text.indexOf("Total Due"));
        assertThat(text).contains("NOTES", "Thank you for your business.", "TERMS", "Net 30. Late payments bear 2% interest.");
        assertThat(text).contains("PAYMENT INFORMATION", "Beneficiary: LUMEN LLC", "Pay online: https://pay.lumen.agency/inv/4471");
        assertThat(text.indexOf("NOTES")).isLessThan(text.indexOf("PAYMENT INFORMATION"));
    }

    /**
     * QA S5 (BUG-S5-021) — the figures of the invoice QA issued (HĐ-1, INV-2026-6FE21D2B), whose billing profile left
     * Currency empty, so the invoice froze none. The PDF printed "150.00", "389.99", "400.13" with no sign anywhere,
     * next to an editor action bar that read "$400.13"; picking USD by hand changed nothing, USD being what a blank
     * profile already resolves to. A blank currency now prints the dollar sign, as every other surface reads it.
     */
    @Test
    void aSheetWithNoCurrencyAtAll_printsTheDollarSign() throws Exception {
        InvoicePdfData data = base()
                .currency(null)
                .subtotal(new BigDecimal("389.99"))
                .discountPercent(new BigDecimal("5"))
                .discountAmount(new BigDecimal("19.50"))
                .taxPercent(new BigDecimal("8"))
                .taxAmount(new BigDecimal("29.64"))
                .totalDue(new BigDecimal("400.13"))
                .items(List.of(
                        InvoicePdfItem.builder().description("Edit day rate").quantity(2)
                                .unitPrice(new BigDecimal("150")).amount(new BigDecimal("300")).build(),
                        InvoicePdfItem.builder().description("Colour grade").quantity(1)
                                .unitPrice(new BigDecimal("99.99")).discountPercent(new BigDecimal("10"))
                                .amount(new BigDecimal("89.99")).build()))
                .build();

        String text = text(data);

        assertThat(text).contains("$150.00", "$300.00", "$99.99", "$89.99",
                "Subtotal", "$389.99", "Discount (5%)", "-$19.50", "Tax (8%)", "$29.64", "Total Due", "$400.13");
    }

    @Test
    void aSheetWithoutEditorFields_printsAsBeforeV99() throws Exception {
        InvoicePdfData data = base()
                .subtotal(new BigDecimal("300")).totalDue(new BigDecimal("250"))
                .items(List.of(InvoicePdfItem.builder().description("Edit A").quantity(1)
                        .unitPrice(new BigDecimal("300")).amount(new BigDecimal("300")).build()))
                .build();

        String text = text(data);

        assertThat(text).contains("INVOICE", "BILL TO", "DUE DATE", "Subtotal", "Less Deposit", "-USD50.00", "Total Due");
        assertThat(text).doesNotContain("Tax").doesNotContain("Discount").doesNotContain("DISC.").doesNotContain("NOTES")
                .doesNotContain("TERMS").doesNotContain("Pay online").doesNotContain("PO / REF");
    }

    @Test
    void depositRow_usesTheRecordedDepositOnlyWhenThePrintedFiguresAddUp_elseTheGap() {
        // V99 invoice: 1000 − 100 + 67.50 − 200 = 767.50 — the recorded deposit prints.
        InvoicePdfData consistent = base().subtotal(new BigDecimal("1000")).discountAmount(new BigDecimal("100"))
                .taxAmount(new BigDecimal("67.50")).depositApplied(new BigDecimal("200")).totalDue(new BigDecimal("767.50"))
                .build();
        assertThat(OpenPdfInvoiceRenderer.depositRow(consistent)).isEqualByComparingTo("200");

        // A pre-VQ-01 row: deposit recorded but totalDue = subtotal — no row, as before (the gap is 0).
        InvoicePdfData legacy = base().subtotal(new BigDecimal("300")).depositApplied(new BigDecimal("50"))
                .totalDue(new BigDecimal("300")).build();
        assertThat(OpenPdfInvoiceRenderer.depositRow(legacy)).isEqualByComparingTo("0");

        // No recorded deposit: the gap between the two printed figures, as before.
        InvoicePdfData gap = base().subtotal(new BigDecimal("300")).totalDue(new BigDecimal("250")).build();
        assertThat(OpenPdfInvoiceRenderer.depositRow(gap)).isEqualByComparingTo("50");
    }

    @Test
    void aVoidedEditedSheet_keepsTheTitle_andStillPrintsNoPaymentBlock() throws Exception {
        InvoicePdfData data = base().title("PRO FORMA").voided(true)
                .subtotal(new BigDecimal("100")).totalDue(new BigDecimal("100")).paymentLink("https://pay.me/1")
                .items(List.of(InvoicePdfItem.builder().description("x").quantity(1).unitPrice(BigDecimal.TEN)
                        .amount(BigDecimal.TEN).build()))
                .build();

        String text = text(data);

        assertThat(text).contains("PRO FORMA", "VOID", "Voided — nothing is due");
        assertThat(text).doesNotContain("PAYMENT INFORMATION").doesNotContain("Pay online");
    }

    @Test
    void groupedLines_printAHeaderRowBeforeEachRunOfTheSameLabel_inTheOrderGiven() throws Exception {
        InvoicePdfData data = base()
                .subtotal(new BigDecimal("40")).totalDue(new BigDecimal("40"))
                .items(List.of(
                        InvoicePdfItem.builder().description("Cut A").quantity(1).unitPrice(BigDecimal.TEN)
                                .amount(BigDecimal.TEN).groupLabel("Brand North").build(),
                        InvoicePdfItem.builder().description("Cut B").quantity(1).unitPrice(BigDecimal.TEN)
                                .amount(BigDecimal.TEN).groupLabel("Brand North").build(),
                        InvoicePdfItem.builder().description("Cut C").quantity(1).unitPrice(BigDecimal.TEN)
                                .amount(BigDecimal.TEN).groupLabel("Brand South").build(),
                        InvoicePdfItem.builder().description("Travel").quantity(1).unitPrice(BigDecimal.TEN)
                                .amount(BigDecimal.TEN).build()))
                .build();

        String text = text(data);

        assertThat(text.indexOf("Brand North")).isLessThan(text.indexOf("Cut A"));
        assertThat(text.indexOf("Brand North")).isEqualTo(text.lastIndexOf("Brand North"));
        assertThat(text.indexOf("Cut B")).isLessThan(text.indexOf("Brand South"));
        assertThat(text.indexOf("Brand South")).isLessThan(text.indexOf("Cut C"));
        assertThat(text.indexOf("Cut C")).isLessThan(text.indexOf("Travel"));
    }

    @Test
    void thePaymentLinkIsClickable_andTextThatIsNotAUrlIsNot() throws Exception {
        byte[] pdf = renderer.render(base().subtotal(BigDecimal.TEN).totalDue(BigDecimal.TEN)
                .paymentLink("https://pay.lumen.agency/inv/4471").build());
        String raw = new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(raw).contains("/URI").contains("https://pay.lumen.agency/inv/4471");

        byte[] plain = renderer.render(base().subtotal(BigDecimal.TEN).totalDue(BigDecimal.TEN)
                .paymentLink("ask us for the link").build());
        assertThat(new String(plain, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("/URI");
        assertThat(new PdfTextExtractor(new PdfReader(plain)).getTextFromPage(1)).contains("Pay online: ask us for the link");
    }

    @Test
    void aDiscountWithoutDeposit_printsNoDepositRow() throws Exception {
        InvoicePdfData data = base().subtotal(new BigDecimal("100")).discountAmount(new BigDecimal("20"))
                .depositApplied(BigDecimal.ZERO).totalDue(new BigDecimal("80"))
                .items(List.of(InvoicePdfItem.builder().description("x").quantity(1).unitPrice(new BigDecimal("100"))
                        .amount(new BigDecimal("100")).build()))
                .build();

        String text = text(data);

        assertThat(text).contains("Discount", "-USD20.00", "Total Due", "USD80.00").doesNotContain("Less Deposit");
        // Hand-built data without a recorded deposit reads the gap net of the discount: still no deposit row.
        assertThat(OpenPdfInvoiceRenderer.depositRow(base().subtotal(new BigDecimal("100"))
                .discountAmount(new BigDecimal("20")).totalDue(new BigDecimal("80")).build())).isEqualByComparingTo("0");
    }

    @Test
    void percentAndLabelsHaveNoTrailingZeros() {
        assertThat(OpenPdfInvoiceRenderer.percent(new BigDecimal("10.000"))).isEqualTo("10%");
        assertThat(OpenPdfInvoiceRenderer.percent(new BigDecimal("7.50"))).isEqualTo("7.5%");
        assertThat(OpenPdfInvoiceRenderer.dueDateLabel(base().dueDateLabel(" due by ").build())).isEqualTo("DUE BY");
        assertThat(OpenPdfInvoiceRenderer.dueDateLabel(base().build())).isEqualTo("DUE DATE");
        assertThat(OpenPdfInvoiceRenderer.title(base().title("  ").build())).isEqualTo("INVOICE");
    }

    /**
     * Final review 2026-10-19 — a long invoice: the column headings repeat on every page, a group heading is never the last
     * thing on a page (it travels with its first line), Subtotal and Total Due stay on one page, and no line is lost.
     */
    @Test
    void aLongInvoice_repeatsTheColumnHeadings_keepsHeadingsWithTheirFirstLine_andTheTotalsTogether() throws Exception {
        List<InvoicePdfItem> items = new java.util.ArrayList<>();
        for (int i = 0; i < 200; i++) {
            items.add(InvoicePdfItem.builder().description("Line " + i + " edit").quantity(1).unitPrice(BigDecimal.ONE)
                    .amount(BigDecimal.ONE).groupLabel("Group " + (i / 7)).build());
        }
        byte[] pdf = renderer.render(base()
                .subtotal(new BigDecimal("200")).totalDue(new BigDecimal("200"))
                .notes("Thank you.\n".repeat(30)).terms("Net 30.\n".repeat(30))
                .items(items).build());

        PdfReader reader = new PdfReader(pdf);
        PdfTextExtractor extractor = new PdfTextExtractor(reader);
        int pages = reader.getNumberOfPages();
        assertThat(pages).isGreaterThan(2);
        StringBuilder all = new StringBuilder();
        int totalsPage = -1;
        for (int page = 1; page <= pages; page++) {
            String text = extractor.getTextFromPage(page);
            all.append(text).append('\n');
            List<String> lines = text.lines().map(String::trim).filter(l -> !l.isEmpty()).toList();
            boolean hasLines = lines.stream().anyMatch(l -> l.startsWith("Line "));
            if (hasLines) {
                assertThat(text).as("page " + page + " repeats the headings").contains("DESCRIPTION", "AMOUNT");
                int lastHeading = -1;
                int lastLine = -1;
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).startsWith("Group ")) {
                        lastHeading = i;
                    }
                    if (lines.get(i).startsWith("Line ")) {
                        lastLine = i;
                    }
                }
                assertThat(lastHeading).as("page " + page + ": no heading after the last line\n" + text)
                        .isLessThan(lastLine);
            }
            if (text.contains("Subtotal")) {
                assertThat(text).as("Total Due on the Subtotal's page").contains("Total Due");
                totalsPage = page;
            }
        }
        assertThat(totalsPage).isPositive();
        for (int i = 0; i < 200; i++) {
            assertThat(all.toString()).as("line " + i + " printed").contains("Line " + i + " edit");
        }
    }
}
