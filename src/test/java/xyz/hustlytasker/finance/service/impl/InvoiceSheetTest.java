package xyz.hustlytasker.finance.service.impl;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.portal.pdf.InvoiceFigures;
import xyz.hustlytasker.task.entity.Task;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Invoice editor (V99) — the money and text rules of {@link InvoiceSheet}, with no Spring and no database: line rounding (per
 * currency), the order discount → tax → amount before deposit, the legacy (no {@code items}) shape, every editor error code
 * with the field it names, and the issues the preview lists instead of throwing.
 */
class InvoiceSheetTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 17, 9, 30);

    private static Task task(String id, String price) {
        return Task.builder().id(id).title("Task " + id).jobPriceUSD(new BigDecimal(price)).build();
    }

    private static CreateInvoiceRequest.LineItem line(String taskId, String description, int qty, String unitPrice,
                                                      String discount) {
        return CreateInvoiceRequest.LineItem.builder().taskId(taskId).description(description).quantity(qty)
                .unitPrice(new BigDecimal(unitPrice)).discountPercent(discount == null ? null : new BigDecimal(discount))
                .build();
    }

    private static CreateInvoiceRequest.CreateInvoiceRequestBuilder request() {
        return CreateInvoiceRequest.builder().clientId(1).billingProfileId("bp").requestedDepositDeduction(BigDecimal.ZERO);
    }

    private static void assertMoney(BigDecimal actual, String expected) {
        assertThat(actual).isEqualByComparingTo(expected);
    }

    /** Asserts {@code call} throws {@code code} naming {@code field} (null = an error about no single field). */
    private static void assertError(Runnable call, ErrorCode code, String field) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(code);
                    if (field == null) {
                        assertThat(e.getFieldErrors()).isNull();
                    } else {
                        assertThat(e.getFieldErrors()).isEqualTo(Map.of(field, code.getMessage()));
                        assertThat(e.getMessage()).endsWith(": " + field);
                    }
                });
    }

    private static List<InvoiceSheet.Line> linesOf(String... amounts) {
        return java.util.Arrays.stream(amounts)
                .map(a -> new InvoiceSheet.Line(null, "l", 1, new BigDecimal(a), null, new BigDecimal(a), 0, null)).toList();
    }

    // ---- lines -----------------------------------------------------------------------------------------------------

    @Test
    void withoutItems_theLinesAreTheTasksAtTheirPrice_unrounded_inSelectionOrder() {
        CreateInvoiceRequest req = request().taskIds(List.of("b", "a")).build();
        List<InvoiceSheet.Line> lines = InvoiceSheet.lines(req, List.of(task("b", "33.334"), task("a", "10")), 2);

        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).taskId()).isEqualTo("b");
        assertThat(lines.get(0).description()).isEqualTo("Task b");
        assertThat(lines.get(0).quantity()).isEqualTo(1);
        assertThat(lines.get(0).amount()).isEqualTo(new BigDecimal("33.334"));
        assertThat(lines.get(0).discountPercent()).isNull();
        assertThat(lines.get(0).groupLabel()).isNull();
        assertThat(lines.get(1).sortOrder()).isEqualTo(1);
    }

    @Test
    void noLineAtAll_is1628_withOrWithoutItems() {
        assertError(() -> InvoiceSheet.lines(request().taskIds(List.of()).build(), List.of(), 2),
                ErrorCode.FINANCE_INVOICE_NO_LINES, null);
        assertError(() -> InvoiceSheet.lines(request().build(), List.of(), 2), ErrorCode.FINANCE_INVOICE_NO_LINES, null);
        assertError(() -> InvoiceSheet.lines(request().taskIds(List.of()).items(List.of()).build(), List.of(), 2),
                ErrorCode.FINANCE_INVOICE_NO_LINES, null);
    }

    @Test
    void lineAmount_isQuantityTimesPriceNetOfTheLineDiscount_roundedHalfUpToTheCurrencyScale() {
        assertMoney(InvoiceSheet.lineAmount(3, new BigDecimal("19.99"), null, 2), "59.97");
        assertMoney(InvoiceSheet.lineAmount(1, new BigDecimal("100"), new BigDecimal("12.5"), 2), "87.50");
        assertMoney(InvoiceSheet.lineAmount(2, new BigDecimal("0.005"), null, 2), "0.01");
        assertMoney(InvoiceSheet.lineAmount(3, new BigDecimal("33.333"), new BigDecimal("10"), 2), "90.00");
        assertMoney(InvoiceSheet.lineAmount(1, new BigDecimal("10"), new BigDecimal("100"), 2), "0.00");
        // 1.005 × 1 is exactly 1.005 in BigDecimal: HALF_UP gives 1.01 (a float would give 1.00 — the editor must not).
        assertMoney(InvoiceSheet.lineAmount(1, new BigDecimal("1.005"), null, 2), "1.01");
        // The dong has no minor unit: 3 × 333,333.5 = 1,000,000.5 → 1,000,001.
        assertMoney(InvoiceSheet.lineAmount(3, new BigDecimal("333333.5"), null, 0), "1000001");
        assertThat(InvoiceSheet.lineAmount(3, new BigDecimal("333333.5"), null, 0).scale()).isZero();
    }

    @Test
    void withItems_everyLineIsComputedByTheServer_taskLinesMustBeSelected_freeLinesAllowed_groupsKept() {
        CreateInvoiceRequest.LineItem grouped = line(null, "Rush fee", 1, "40", null);
        grouped.setGroupLabel("  Brand A  ");
        CreateInvoiceRequest req = request().taskIds(List.of("t1"))
                .items(List.of(line("t1", "  Edit of the launch film ", 2, "150", "10"), grouped))
                .build();
        List<InvoiceSheet.Line> lines = InvoiceSheet.lines(req, List.of(task("t1", "999")), 2);

        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).description()).isEqualTo("Edit of the launch film");
        assertMoney(lines.get(0).amount(), "270.00");
        assertMoney(lines.get(0).unitPrice(), "150");
        assertThat(lines.get(1).taskId()).isNull();
        assertMoney(lines.get(1).amount(), "40.00");
        assertThat(lines.get(1).sortOrder()).isEqualTo(1);
        assertThat(lines.get(1).groupLabel()).isEqualTo("Brand A");
    }

    @Test
    void aZeroLineDiscount_isStoredAsNone() {
        CreateInvoiceRequest req = request().items(List.of(line(null, "x", 1, "10", "0"))).build();
        assertThat(InvoiceSheet.lines(req, List.of(), 2).getFirst().discountPercent()).isNull();
    }

    @Test
    void anUnusableLine_is1630_namingTheLineAndTheField() {
        assertError(() -> InvoiceSheet.lines(request().taskIds(List.of("t1"))
                        .items(List.of(line("t1", "ok", 1, "1", null), line("t2", "x", 1, "1", null))).build(),
                List.of(task("t1", "1")), 2), ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[1].taskId");
        assertError(() -> InvoiceSheet.lines(request().items(List.of(line(null, " \u0000 ", 1, "1", null))).build(),
                List.of(), 2), ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[0].description");
        assertError(() -> InvoiceSheet.lines(request().items(List.of(line(null, "x", 0, "1", null))).build(),
                List.of(), 2), ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[0].quantity");
        assertError(() -> InvoiceSheet.lines(request().items(List.of(line(null, "x", 1, "-0.01", null))).build(),
                List.of(), 2), ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[0].unitPrice");
        assertError(() -> InvoiceSheet.lines(request().items(List.of(line(null, "x", 1, "1", "100.5"))).build(),
                List.of(), 2), ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[0].discountPercent");
        List<CreateInvoiceRequest.LineItem> withNull = new ArrayList<>();
        withNull.add(null);
        assertError(() -> InvoiceSheet.lines(request().items(withNull).build(), List.of(), 2),
                ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[0]");
    }

    // ---- totals ----------------------------------------------------------------------------------------------------

    @Test
    void totals_withoutDiscountOrTax_amountBeforeDepositIsTheSubtotal() {
        InvoiceSheet.Totals t = InvoiceSheet.totals(linesOf("100", "200.50"), request().build(), 2);
        assertMoney(t.subtotal(), "300.50");
        assertMoney(t.discountAmount(), "0");
        assertThat(t.discountPercent()).isNull();
        assertMoney(t.taxPercent(), "0");
        assertMoney(t.taxAmount(), "0");
        assertMoney(t.amountBeforeDeposit(), "300.50");
    }

    @Test
    void totals_legacyUnroundedSubtotal_isKeptAsIs() {
        InvoiceSheet.Totals t = InvoiceSheet.totals(linesOf("33.334", "10"), request().build(), 2);
        assertThat(t.subtotal()).isEqualTo(new BigDecimal("43.334"));
        assertThat(t.amountBeforeDeposit()).isEqualTo(new BigDecimal("43.334"));
    }

    @Test
    void totals_percentDiscountThenTaxOnTheDiscountedSubtotal_roundedEachStep() {
        InvoiceSheet.Totals t = InvoiceSheet.totals(linesOf("333.33"),
                request().discountPercent(new BigDecimal("10")).taxPercent(new BigDecimal("7.5")).build(), 2);
        // 333.33 × 10% = 33.333 → 33.33; taxable 300.00; × 7.5% = 22.50
        assertMoney(t.discountAmount(), "33.33");
        assertMoney(t.discountPercent(), "10");
        assertMoney(t.taxAmount(), "22.50");
        assertMoney(t.amountBeforeDeposit(), "322.50");
    }

    @Test
    void totals_halfCentsRoundUp_atTheDiscountAndAtTheTax() {
        // 0.25 × 10% = 0.025 → 0.03; taxable 0.22 × 12.5% = 0.0275 → 0.03; 0.22 + 0.03 = 0.25.
        InvoiceSheet.Totals t = InvoiceSheet.totals(linesOf("0.25"),
                request().discountPercent(new BigDecimal("10")).taxPercent(new BigDecimal("12.5")).build(), 2);
        assertMoney(t.discountAmount(), "0.03");
        assertMoney(t.taxAmount(), "0.03");
        assertMoney(t.amountBeforeDeposit(), "0.25");
    }

    @Test
    void totals_inDong_roundToWholeUnits() {
        InvoiceSheet.Totals t = InvoiceSheet.totals(linesOf("1000001"),
                request().discountPercent(new BigDecimal("3")).taxPercent(new BigDecimal("8")).build(), 0);
        // 1,000,001 × 3% = 30,000.03 → 30,000; taxable 970,001 × 8% = 77,600.08 → 77,600.
        assertMoney(t.discountAmount(), "30000");
        assertMoney(t.taxAmount(), "77600");
        assertMoney(t.amountBeforeDeposit(), "1047601");
    }

    @Test
    void totals_amountDiscount_winsOnlyWhenNoPercent_andMayNotExceedTheSubtotal_1632() {
        InvoiceSheet.Totals amount = InvoiceSheet.totals(linesOf("100"),
                request().discountAmount(new BigDecimal("25")).build(), 2);
        assertMoney(amount.discountAmount(), "25");
        assertThat(amount.discountPercent()).isNull();
        assertMoney(amount.amountBeforeDeposit(), "75");

        InvoiceSheet.Totals both = InvoiceSheet.totals(linesOf("100"),
                request().discountPercent(new BigDecimal("50")).discountAmount(new BigDecimal("25")).build(), 2);
        assertMoney(both.discountAmount(), "50");

        assertError(() -> InvoiceSheet.totals(linesOf("100"), request().discountAmount(new BigDecimal("100.01")).build(), 2),
                ErrorCode.FINANCE_INVOICE_DISCOUNT_TOO_LARGE, "discountAmount");
        assertError(() -> InvoiceSheet.totals(linesOf("100"), request().discountAmount(new BigDecimal("-1")).build(), 2),
                ErrorCode.FINANCE_INVOICE_DISCOUNT_TOO_LARGE, "discountAmount");
        assertMoney(InvoiceSheet.totals(linesOf("100"), request().discountAmount(new BigDecimal("100")).build(), 2)
                .amountBeforeDeposit(), "0");
        // A zero percent is no percent: the amount applies.
        assertMoney(InvoiceSheet.totals(linesOf("100"),
                request().discountPercent(BigDecimal.ZERO).discountAmount(new BigDecimal("5")).build(), 2)
                .discountAmount(), "5");
    }

    @Test
    void totals_fullDiscountWithTax_neverGoesNegative() {
        InvoiceSheet.Totals t = InvoiceSheet.totals(linesOf("80"),
                request().discountPercent(new BigDecimal("100")).taxPercent(new BigDecimal("20")).build(), 2);
        assertMoney(t.discountAmount(), "80");
        assertMoney(t.taxAmount(), "0");
        assertMoney(t.amountBeforeDeposit(), "0");
    }

    @Test
    void totals_ofAZeroSheet_areZero() {
        InvoiceSheet.Totals t = InvoiceSheet.totals(linesOf("0"), request().taxPercent(new BigDecimal("10")).build(), 2);
        assertMoney(t.subtotal(), "0");
        assertMoney(t.taxAmount(), "0");
        assertMoney(t.amountBeforeDeposit(), "0");
    }

    // ---- texts -----------------------------------------------------------------------------------------------------

    @Test
    void texts_areTrimmed_controlCharactersDropped_lineBreaksKept_blankIsNull() {
        assertThat(InvoiceSheet.text("  Hello\u0000 world  \r\nsecond\u001F line\rthird  ", 100))
                .isEqualTo("Hello world\nsecond line\nthird");
        assertThat(InvoiceSheet.text("   ", 100)).isNull();
        assertThat(InvoiceSheet.text("\u0007", 100)).isNull();
        assertThat(InvoiceSheet.text(null, 100)).isNull();
        assertThat(InvoiceSheet.text("abcdef", 3)).isEqualTo("abc");
        // Markup is just text here: nothing interprets it downstream (OpenPDF phrases, React text).
        assertThat(InvoiceSheet.text("<b>bold</b> <script>x</script>", 100)).isEqualTo("<b>bold</b> <script>x</script>");
        // Unicode is kept as typed (the PDF's font limits are a rendering matter, not the sheet's).
        assertThat(InvoiceSheet.text("Công ty Ánh Dương — €", 100)).isEqualTo("Công ty Ánh Dương — €");
    }

    @Test
    void cleaners_emailPaymentLinkCurrencyAndCustomNumber_reject_1633() {
        assertThat(InvoiceSheet.email(" a@b.co ")).isEqualTo("a@b.co");
        assertThat(InvoiceSheet.email("")).isNull();
        assertThatThrownBy(() -> InvoiceSheet.email("not an email")).isInstanceOf(AppException.class);

        assertThat(InvoiceSheet.paymentLink(" https://pay.example.com/x?y=1 ")).isEqualTo("https://pay.example.com/x?y=1");
        assertThat(InvoiceSheet.paymentLink("HTTP://pay.example.com")).isEqualTo("HTTP://pay.example.com");
        assertThat(InvoiceSheet.paymentLink(null)).isNull();
        for (String bad : List.of("javascript:alert(1)", "https://pay.example.com/a b", "ftp://x.y", "https://",
                "data:text/html,x", "//pay.example.com", "https://exa mple.com")) {
            assertThatThrownBy(() -> InvoiceSheet.paymentLink(bad)).as(bad).isInstanceOf(AppException.class);
        }

        assertThat(InvoiceSheet.invoiceNumber(" INV-2026/0042 ")).isEqualTo("INV-2026/0042");
        assertThat(InvoiceSheet.invoiceNumber(" ")).isNull();
        assertThatThrownBy(() -> InvoiceSheet.invoiceNumber("INV 42")).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> InvoiceSheet.invoiceNumber("-42")).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> InvoiceSheet.invoiceNumber("A".repeat(41))).isInstanceOf(AppException.class);

        assertThat(InvoiceSheet.currency(" € ")).isEqualTo("€");
        assertThat(InvoiceSheet.currency(" ")).isNull();
        assertThatThrownBy(() -> InvoiceSheet.currency("US\nD")).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> InvoiceSheet.currency("DOLLARS-US")).isInstanceOf(AppException.class);
    }

    @Test
    void compute_ofTheWholeRequest_cleansEveryText_andFreezesTheCurrency() {
        CreateInvoiceRequest req = request()
                .items(List.of(line(null, "Retainer", 1, "100", null)))
                .invoiceNumber("A-1").title(" Tax invoice ").dueDateLabel("Payment due").poReference("PO-7")
                .notes("Thanks!").terms("Net 30").paymentLink("https://pay.me/1").currency(" € ")
                .billTo(CreateInvoiceRequest.Party.builder().name("Acme").address("1 Road\nTown").email("ap@acme.io").build())
                .issuer(CreateInvoiceRequest.Party.builder().name("Lumen").build())
                .build();
        InvoiceSheet.Sheet sheet = InvoiceSheet.compute(req, List.of(), "USD", NOW);
        InvoiceSheet.Texts t = sheet.texts();
        assertThat(sheet.issues()).isEmpty();
        assertThat(t.invoiceNumber()).isEqualTo("A-1");
        assertThat(t.title()).isEqualTo("Tax invoice");
        assertThat(t.dueDateLabel()).isEqualTo("Payment due");
        assertThat(t.poReference()).isEqualTo("PO-7");
        assertThat(t.notes()).isEqualTo("Thanks!");
        assertThat(t.terms()).isEqualTo("Net 30");
        assertThat(t.paymentLink()).isEqualTo("https://pay.me/1");
        assertThat(t.currency()).isEqualTo("€");
        assertThat(sheet.currency()).isEqualTo("€");
        assertThat(sheet.scale()).isEqualTo(2);
        assertThat(t.billTo().name()).isEqualTo("Acme");
        assertThat(t.billTo().address()).isEqualTo("1 Road\nTown");
        assertThat(t.billTo().email()).isEqualTo("ap@acme.io");
        assertThat(t.issuer().name()).isEqualTo("Lumen");
        assertThat(t.issuer().address()).isNull();
        assertThat(sheet.issueDate()).isEqualTo(NOW);

        InvoiceSheet.Sheet defaults = InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "1", null))).build(),
                List.of(), "₫", NOW);
        assertThat(defaults.texts().billTo().isEmpty()).isTrue();
        // Final review 2026-10-19: a dong symbol the PDF font cannot print is frozen as "VND" (the paper shows the same).
        assertThat(defaults.currency()).isEqualTo("VND");
        assertThat(defaults.scale()).isZero();
    }

    @Test
    void aProfileDongSymbol_isPrintedAsVND_otherCurrenciesAsStored() {
        CreateInvoiceRequest req = request().items(List.of(line(null, "x", 1, "1", null))).build();
        for (String dong : List.of("₫", "đ", "VNĐ", " vnđ ", "VND")) {
            assertThat(InvoiceSheet.compute(req, List.of(), dong, NOW).currency()).as(dong).isEqualTo("VND");
        }
        assertThat(InvoiceSheet.compute(req, List.of(), "$", NOW).currency()).isEqualTo("$");
        assertThat(InvoiceSheet.compute(req, List.of(), "€", NOW).currency()).isEqualTo("€");
        // An override typed on the sheet is the admin's choice (cleaned, not rewritten).
        CreateInvoiceRequest typed = request().items(List.of(line(null, "x", 1, "1", null))).currency("USD").build();
        assertThat(InvoiceSheet.compute(typed, List.of(), "₫", NOW).currency()).isEqualTo("USD");
    }

    @Test
    void text_isComposed_soADecomposedAccentIsOneCharacter() {
        String decomposed = "Cafe\u0301 Sa\u0300i Go\u0300n";
        assertThat(decomposed).hasSize(15);
        assertThat(InvoiceSheet.text(decomposed, 120)).isEqualTo("Caf\u00e9 S\u00e0i G\u00f2n").hasSize(12);
    }

    @Test
    void absurdDigits_areRefusedBeforeAnyArithmetic_fast() {
        long started = System.nanoTime();
        assertError(() -> InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "10", "1E-2000000"))).build(),
                List.of(), "$", NOW), ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[0].discountPercent");
        assertError(() -> InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "1E-2000000", null))).build(),
                List.of(), "$", NOW), ErrorCode.FINANCE_INVOICE_LINE_INVALID, "items[0].unitPrice");
        assertError(() -> InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "10", null)))
                .discountPercent(new BigDecimal("1E-2000000")).build(), List.of(), "$", NOW), ErrorCode.BAD_REQUEST,
                "discountPercent");
        assertError(() -> InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "10", null)))
                .discountAmount(new BigDecimal("1E-2000000")).build(), List.of(), "$", NOW), ErrorCode.BAD_REQUEST,
                "discountAmount");
        assertError(() -> InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "10", null)))
                .taxPercent(new BigDecimal("1E-2000000")).build(), List.of(), "$", NOW), ErrorCode.BAD_REQUEST, "taxPercent");
        assertError(() -> InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "10", null)))
                .requestedDepositDeduction(new BigDecimal("1E-2000000")).build(), List.of(), "$", NOW),
                ErrorCode.BAD_REQUEST, "requestedDepositDeduction");
        assertThat((System.nanoTime() - started) / 1_000_000).as("ms").isLessThan(2_000);
        // A browser's longest double (17 significant digits) is fine.
        InvoiceSheet.Sheet sheet = InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "0.30000000000000004",
                "12.345678901234567"))).build(), List.of(), "$", NOW);
        assertMoney(sheet.totals().subtotal(), "0.26");
        assertThat(InvoiceSheet.bounded(new BigDecimal("1E+20"), 13)).isFalse();
        assertThat(InvoiceSheet.bounded(new BigDecimal("999999999999.123456"), 13)).isTrue();
        assertThat(InvoiceSheet.bounded(null, 3)).isTrue();
    }

    @Test
    void compute_collectsMalformedFieldsAsIssues_inAFixedOrder_andCreateThrowsTheFirst() {
        CreateInvoiceRequest req = request()
                .items(List.of(line(null, "x", 1, "1", null)))
                .invoiceNumber("bad number").paymentLink("javascript:alert(1)").currency("A\nB")
                .billTo(CreateInvoiceRequest.Party.builder().name("Acme").email("nope").build())
                .issuer(CreateInvoiceRequest.Party.builder().email("also nope").build())
                .issueDate(NOW.plusDays(400))
                .dueDate(NOW.plusDays(399))
                .build();
        InvoiceSheet.Sheet sheet = InvoiceSheet.compute(req, List.of(), "USD", NOW);

        assertThat(sheet.issues()).extracting(InvoiceSheet.Issue::field).containsExactly(
                "invoiceNumber", "paymentLink", "currency", "billTo.email", "issuer.email", "issueDate", "dueDate");
        assertThat(sheet.issues()).extracting(InvoiceSheet.Issue::code).containsExactly(
                ErrorCode.FINANCE_INVOICE_FIELD_INVALID, ErrorCode.FINANCE_INVOICE_FIELD_INVALID,
                ErrorCode.FINANCE_INVOICE_FIELD_INVALID, ErrorCode.FINANCE_INVOICE_FIELD_INVALID,
                ErrorCode.FINANCE_INVOICE_FIELD_INVALID, ErrorCode.FINANCE_INVOICE_FIELD_INVALID,
                ErrorCode.FINANCE_INVOICE_DUE_BEFORE_ISSUE);
        // The malformed values never reach the sheet; the figures are still there.
        assertThat(sheet.texts().paymentLink()).isNull();
        assertThat(sheet.texts().billTo().name()).isEqualTo("Acme");
        assertThat(sheet.texts().billTo().email()).isNull();
        assertThat(sheet.currency()).isEqualTo("USD");
        assertMoney(sheet.totals().subtotal(), "1.00");

        assertError(sheet::requireNoIssues, ErrorCode.FINANCE_INVOICE_FIELD_INVALID, "invoiceNumber");
    }

    @Test
    void compute_dueDateRule_comparesDates_notTimes_1631() {
        LocalDateTime issue = LocalDateTime.of(2026, 10, 17, 9, 0);
        CreateInvoiceRequest.CreateInvoiceRequestBuilder base = request().items(List.of(line(null, "x", 1, "1", null)))
                .issueDate(issue);
        assertThat(InvoiceSheet.compute(base.dueDate(LocalDateTime.of(2026, 10, 17, 0, 0)).build(), List.of(), "$", NOW)
                .issues()).isEmpty();
        assertThat(InvoiceSheet.compute(base.dueDate(null).build(), List.of(), "$", NOW).issues()).isEmpty();
        InvoiceSheet.Sheet before = InvoiceSheet.compute(base.dueDate(LocalDateTime.of(2026, 10, 16, 23, 59)).build(),
                List.of(), "$", NOW);
        assertError(before::requireNoIssues, ErrorCode.FINANCE_INVOICE_DUE_BEFORE_ISSUE, "dueDate");
        // Without an issue date the issue date is now: a due date before today is refused too.
        InvoiceSheet.Sheet beforeNow = InvoiceSheet.compute(request().items(List.of(line(null, "x", 1, "1", null)))
                .dueDate(NOW.minusDays(1)).build(), List.of(), "$", NOW);
        assertThat(beforeNow.issues()).extracting(InvoiceSheet.Issue::field).containsExactly("dueDate");
    }

    @Test
    void compute_issueDateWindow_isAYearEitherWay() {
        CreateInvoiceRequest.CreateInvoiceRequestBuilder base = request().items(List.of(line(null, "x", 1, "1", null)));
        assertThat(InvoiceSheet.compute(base.issueDate(NOW.minusDays(InvoiceSheet.ISSUE_DATE_WINDOW_DAYS)).build(),
                List.of(), "$", NOW).issues()).isEmpty();
        assertThat(InvoiceSheet.compute(base.issueDate(NOW.minusDays(InvoiceSheet.ISSUE_DATE_WINDOW_DAYS + 1)).build(),
                List.of(), "$", NOW).issues()).extracting(InvoiceSheet.Issue::field).containsExactly("issueDate");
        assertThat(InvoiceSheet.compute(base.issueDate(NOW.plusDays(InvoiceSheet.ISSUE_DATE_WINDOW_DAYS + 1)).build(),
                List.of(), "$", NOW).issues()).extracting(InvoiceSheet.Issue::field).containsExactly("issueDate");
    }

    @Test
    void unlinedTaskIds_areTheSelectedTasksNoLineNames() {
        CreateInvoiceRequest req = request().taskIds(List.of("t1", "t2", "t3"))
                .items(List.of(line("t1", "a", 1, "1", null), line(null, "Brand B — 2 films", 2, "50", null))).build();
        InvoiceSheet.Sheet sheet = InvoiceSheet.compute(req, List.of(task("t1", "1"), task("t2", "1"), task("t3", "1")),
                "$", NOW);
        assertThat(sheet.unlinedTaskIds(req.getTaskIds())).containsExactly("t2", "t3");
    }

    @Test
    void currencyScale_isZeroForTheDongOnly() {
        assertThat(InvoiceFigures.scaleOf("VND")).isZero();
        assertThat(InvoiceFigures.scaleOf(" vnd ")).isZero();
        assertThat(InvoiceFigures.scaleOf("₫")).isZero();
        assertThat(InvoiceFigures.scaleOf("đ")).isZero();
        assertThat(InvoiceFigures.scaleOf("VNĐ")).isZero();
        assertThat(InvoiceFigures.scaleOf("$")).isEqualTo(2);
        assertThat(InvoiceFigures.scaleOf("USD")).isEqualTo(2);
        assertThat(InvoiceFigures.scaleOf("¥")).isEqualTo(2);
        assertThat(InvoiceFigures.scaleOf(null)).isEqualTo(2);
        assertThat(InvoiceFigures.scaleOf(" ")).isEqualTo(2);
    }

    @Test
    void printedDeposit_isTheRecordedDepositWhenTheFiguresAddUp_elseTheGapNetOfDiscountAndTax() {
        // Editor invoice: 1000 − 100 + 67.50 − 200 = 767.50.
        assertMoney(InvoiceFigures.printedDeposit(new BigDecimal("1000"), new BigDecimal("100"), new BigDecimal("67.50"),
                new BigDecimal("200"), new BigDecimal("767.50")), "200");
        // Editor invoice with a discount and NO deposit: no deposit row (the discount is not a deposit).
        assertMoney(InvoiceFigures.printedDeposit(new BigDecimal("100"), new BigDecimal("20"), BigDecimal.ZERO,
                BigDecimal.ZERO, new BigDecimal("80")), "0");
        // Pre-VQ-01 row: 50 recorded but totalDue = subtotal — no row, as it printed.
        assertMoney(InvoiceFigures.printedDeposit(new BigDecimal("300"), BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("50"), new BigDecimal("300")), "0");
        // Nothing recorded (hand-built data): the printed gap.
        assertMoney(InvoiceFigures.printedDeposit(new BigDecimal("300"), null, null, null, new BigDecimal("250")), "50");
        assertMoney(InvoiceFigures.printedDeposit(null, null, null, null, new BigDecimal("250")), "0");
    }
}
