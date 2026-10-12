package xyz.hustlytasker.portal.pdf;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R3 VQ-07 (2026-10-09) — a voided invoice's PDF says VOID and shows no amount due; an issued invoice prints the issuer
 * frozen in its snapshot. Text extracted from the rendered PDF, as the client reads it.
 */
class OpenPdfInvoiceRendererVoidTest {

    private final OpenPdfInvoiceRenderer renderer = new OpenPdfInvoiceRenderer();
    private final ObjectMapper objectMapper = new ObjectMapper();

    private static final String SNAPSHOT = "{\"issuerName\":\"Lumen Agency\",\"beneficiaryName\":\"NGUYEN VAN A\","
            + "\"bankName\":\"Vietcombank\",\"accountNumber\":\"0011223344\",\"swiftCode\":\"BFTVVNVX\","
            + "\"address\":\"Hoi An\",\"currency\":\"USD\",\"notes\":\"internal only\",\"profileName\":\"Main\"}";

    private static InvoicePortalQuery.InvoiceView view(String status, String snapshot) {
        return new InvoicePortalQuery.InvoiceView("inv-1", "INV-2026-AB12CD34", 7, "ws-1",
                LocalDateTime.of(2026, 10, 9, 10, 0), null, new BigDecimal("300"), new BigDecimal("250"), status, null,
                snapshot);
    }

    private static final List<InvoicePortalQuery.InvoiceItemView> ITEMS = List.of(
            new InvoicePortalQuery.InvoiceItemView("inv-1", "Edit A", 1, new BigDecimal("300"), new BigDecimal("300")));

    private String text(InvoicePdfData data) throws Exception {
        return new PdfTextExtractor(new PdfReader(renderer.render(data))).getTextFromPage(1);
    }

    @Test
    void aVoidInvoice_saysVoid_nothingDue_noTotalDueNoDepositNoPaymentInstructions() throws Exception {
        String text = text(IssuedInvoicePdf.of(view("VOID", SNAPSHOT), ITEMS, objectMapper));

        assertThat(text).as(text.replace('\n', '|'))
                .contains("INVOICE", "VOID", "Voided", "nothing is due", "INV-2026-AB12CD34", "Lumen Agency",
                        "Subtotal", "USD300.00")
                .doesNotContain("Total Due")
                .doesNotContain("USD250.00")
                .doesNotContain("Less Deposit")
                .doesNotContain("PAYMENT INFORMATION")
                .doesNotContain("0011223344");
    }

    @Test
    void anIssuedInvoice_isUnchanged_andPrintsTheFrozenIssuer_neverInternalFields() throws Exception {
        String text = text(IssuedInvoicePdf.of(view("SENT", SNAPSHOT), ITEMS, objectMapper));

        assertThat(text).as(text.replace('\n', '|'))
                .contains("Lumen Agency", "INVOICE", "Subtotal", "USD300.00", "Less Deposit", "-USD50.00", "Total Due",
                        "USD250.00", "PAYMENT INFORMATION", "NGUYEN VAN A", "0011223344")
                .doesNotContain("VOID")
                .doesNotContain("nothing is due")
                .doesNotContain("internal only")
                .doesNotContain("Main");
    }

    @Test
    void theSnapshotReader_whitelistsAndReadsTheIssuer_andNeverThrows() {
        IssuedInvoiceSnapshot s = IssuedInvoiceSnapshot.read(SNAPSHOT, objectMapper);
        assertThat(s.issuerName()).isEqualTo("Lumen Agency");
        assertThat(s.billing().accountNumber()).isEqualTo("0011223344");
        assertThat(s.billing().currency()).isEqualTo("USD");

        // An invoice issued before the issuer was frozen (and not reached by V79): no issuer, bank block intact.
        IssuedInvoiceSnapshot legacy = IssuedInvoiceSnapshot.read("{\"beneficiaryName\":\"B\",\"issuerName\":\"  \"}",
                objectMapper);
        assertThat(legacy.issuerName()).isNull();
        assertThat(legacy.billing().beneficiaryName()).isEqualTo("B");

        for (String broken : new String[]{null, "", "  ", "[1,2]", "not json"}) {
            IssuedInvoiceSnapshot empty = IssuedInvoiceSnapshot.read(broken, objectMapper);
            assertThat(empty.issuerName()).isNull();
            assertThat(empty.billing()).isNull();
        }
    }

    @Test
    void withoutAFrozenIssuer_theHeaderFallsBackToTheFrozenBeneficiary_notTheLiveAgency() throws Exception {
        String text = text(IssuedInvoicePdf.of(view("SENT", "{\"beneficiaryName\":\"NGUYEN VAN A\",\"currency\":\"USD\"}"),
                ITEMS, objectMapper));

        assertThat(text).contains("NGUYEN VAN A");
    }
}
