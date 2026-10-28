package xyz.hustlytasker.finance;

import com.jayway.jsonpath.JsonPath;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.request.RecordPaymentRequest;
import xyz.hustlytasker.finance.dto.response.InvoicePreviewResponse;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.finance.service.PaymentService;
import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.portal.pdf.InvoicePdfData;
import xyz.hustlytasker.portal.pdf.InvoicePdfRenderer;
import xyz.hustlytasker.portal.service.PortalInvoiceService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Invoice editor (V99, 2026-10-17), real Postgres — every field the admin edits on the sheet is stored on the invoice and
 * reads back identically from create's response, the admin's list, the client portal and the PDF data; the preview computes
 * exactly what create commits; the money rules keep working (deposit cap at the amount payable, net total due, a $0 invoice
 * stays SENT, PAID only when payments cover what is owed with the discount and tax, VOID refuses payments, 1608); the
 * editor's errors (1628-1634) carry the field they are about; one Create submission with an Idempotency-Key is ONE invoice;
 * invoices without the new fields (pre-V99 rows) read as they did.
 */
class FinanceInvoiceEditorIntegrationTest extends AbstractIntegrationTest {

    @Autowired private JdbcTemplate accessFixtureJdbc;
    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private InvoiceService invoiceService;
    @Autowired private PaymentService paymentService;
    @Autowired private InvoicePortalQuery invoicePortalQuery;
    @Autowired private PortalInvoiceService portalInvoiceService;
    @Autowired private InvoicePdfRenderer invoicePdfRenderer;
    @Autowired private xyz.hustlytasker.finance.service.InvoicePdfService invoicePdfService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private BillingProfileRepository billingProfileRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private JdbcTemplate jdbc;

    private record Fixture(User admin, String workspaceId, String profileId, String billingProfileId, Integer clientId,
                           String clientName) {
        String adminId() {
            return admin.getId();
        }
    }

    private Fixture fixture(String tag, String deposit, String currency) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Profile profile = profileRepository.save(Profile.builder().name("ED_" + tag + "_" + suffix).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("EDWS_" + tag + "_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("ed_" + tag + "_" + suffix)
                .email("ed_" + tag + "_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        BillingProfile bp = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("LUMEN LLC").bankName("First Bank").accountNumber("123456").swiftCode("FRSTUS33")
                .currency(currency).profileId(profile.getId()).build());
        String clientName = "EdClient_" + suffix;
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', ?, now()) RETURNING id",
                Integer.class, clientName, profile.getId(), new BigDecimal(deposit));
        return new Fixture(admin, ws.getId(), profile.getId(), bp.getId(), clientId, clientName);
    }

    private Fixture fixture(String tag) {
        return fixture(tag, "0", "USD");
    }

    private String task(Fixture f, String price) {
        return task(f, price, null);
    }

    private String task(Fixture f, String price, String periodId) {
        return taskRepository.save(Task.builder().title("ED task " + UUID.randomUUID()).workspaceId(f.workspaceId())
                .clientId(f.clientId()).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(new BigDecimal(price))
                .payrollPeriodId(periodId).invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0)
                .build()).getId();
    }

    private String period(Fixture f, String name) {
        String id = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO \"PayrollPeriod\" (id, \"workspaceId\", \"profileId\", name, status, \"createdAt\", "
                + "\"updatedAt\") VALUES (?, ?, ?, ?, 'OPEN', ?, ?)", id, f.workspaceId(), f.profileId(), name, now, now);
        return id;
    }

    private static CreateInvoiceRequest.LineItem line(String taskId, String description, int qty, String price,
                                                      String discount, String group) {
        return CreateInvoiceRequest.LineItem.builder().taskId(taskId).description(description).quantity(qty)
                .unitPrice(new BigDecimal(price)).discountPercent(discount == null ? null : new BigDecimal(discount))
                .groupLabel(group).build();
    }

    private static CreateInvoiceRequest.CreateInvoiceRequestBuilder base(Fixture f) {
        return CreateInvoiceRequest.builder().clientId(f.clientId()).billingProfileId(f.billingProfileId())
                .requestedDepositDeduction(BigDecimal.ZERO);
    }

    private static void assertMoney(String expected, BigDecimal actual, String message) {
        assertNotNull(actual, message + " (null)");
        assertEquals(0, new BigDecimal(expected).compareTo(actual), message + " (was " + actual + ")");
    }

    private BigDecimal balance(Fixture f) {
        return clientRepository.findById(f.clientId()).orElseThrow().getDepositBalance();
    }

    private Invoice row(String id) {
        return invoiceRepository.findById(id).orElseThrow();
    }

    private long invoicesOf(Fixture f) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Invoice\" WHERE \"workspaceId\" = ?", Long.class, f.workspaceId());
    }

    private InvoiceTaskStatus taskState(String taskId) {
        return taskRepository.findById(taskId).orElseThrow().getInvoiceStatus();
    }

    private static ErrorCode codeOf(Runnable call) {
        return assertThrows(AppException.class, call::run).getErrorCode();
    }

    private String pdfText(InvoicePdfData data) throws Exception {
        return new PdfTextExtractor(new PdfReader(invoicePdfRenderer.render(data))).getTextFromPage(1);
    }

    // ---- every field, end to end -----------------------------------------------------------------------------------

    @Test
    void anEditedSheet_isStoredWhole_previewEqualsCreate_andTheListPortalAndPdfPrintIt() throws Exception {
        Fixture f = fixture("all", "300", "USD");
        String t1 = task(f, "999");
        String t2 = task(f, "600");
        LocalDateTime issue = LocalDate.now().minusDays(3).atStartOfDay();
        CreateInvoiceRequest req = base(f)
                .taskIds(List.of(t1, t2))
                .items(List.of(
                        line(t1, "Launch film — edit", 2, "250", "10", "Brand North"),   // 450.00
                        line(t2, "Teaser cut", 1, "600", null, "Brand North"),           // 600.00
                        line(null, "Rush fee", 1, "50", null, null)))                    //  50.00
                .requestedDepositDeduction(new BigDecimal("500"))
                .title("Tax invoice").issueDate(issue).dueDate(issue.plusDays(30)).dueDateLabel("Payment due")
                .poReference("PO-4471").notes("Thank you!\nSee you soon.").terms("Net 30")
                .paymentLink("https://pay.example.com/inv/4471")
                .discountPercent(new BigDecimal("10")).taxPercent(new BigDecimal("8"))
                .billTo(CreateInvoiceRequest.Party.builder().name("Northwind Traders").address("1 Harbour St\nSydney")
                        .email("ap@northwind.example").build())
                .issuer(CreateInvoiceRequest.Party.builder().address("12 Studio Lane").email("billing@lumen.example").build())
                .clientEmail("ap@northwind.example")
                .build();

        // subtotal 1100; discount 10% = 110; tax 8% of 990 = 79.20; payable 1069.20; deposit min(500, 300) = 300; due 769.20.
        InvoicePreviewResponse preview = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), req);
        assertEquals(List.of(), preview.getIssues());
        assertMoney("1100", preview.getSubtotalAmount(), "preview subtotal");
        assertMoney("110", preview.getDiscountAmount(), "preview discount");
        assertMoney("79.20", preview.getTaxAmount(), "preview tax");
        assertMoney("1069.20", preview.getAmountBeforeDeposit(), "preview payable");
        assertMoney("300", preview.getExpectedDepositDeduction(), "preview deposit");
        assertMoney("769.20", preview.getTotalDue(), "preview total");
        assertEquals("USD", preview.getCurrency());
        assertEquals(2, preview.getCurrencyScale());
        assertEquals(issue, preview.getIssueDate());
        assertEquals(f.clientName(), preview.getDefaultBillToName());
        assertNotNull(preview.getDefaultIssuerName());
        assertEquals(List.of(), preview.getUnlinedTaskIds());
        assertEquals(List.of("450.00", "600.00", "50.00"),
                preview.getItems().stream().map(i -> i.getAmount().toPlainString()).toList());

        InvoiceResponse created = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), req);

        // Preview == create, figure by figure.
        assertEquals(0, preview.getSubtotalAmount().compareTo(created.getSubtotalAmount()));
        assertEquals(0, preview.getDiscountAmount().compareTo(created.getDiscountAmount()));
        assertEquals(0, preview.getTaxAmount().compareTo(created.getTaxAmount()));
        assertEquals(0, preview.getExpectedDepositDeduction().compareTo(created.getClientDepositDeducted()));
        assertEquals(0, preview.getTotalDue().compareTo(created.getTotalDue()));
        assertMoney("300", created.getDepositApplied(), "printed deposit");
        assertEquals("SENT", created.getStatus());
        assertMoney("0", balance(f), "deposit taken once, capped by the balance");
        assertEquals(InvoiceTaskStatus.INVOICED, taskState(t1));
        assertEquals(InvoiceTaskStatus.INVOICED, taskState(t2));

        // The response carries the whole sheet.
        assertEquals("Tax invoice", created.getTitle());
        assertEquals(issue, created.getIssueDate());
        assertEquals("Payment due", created.getDueDateLabel());
        assertEquals("PO-4471", created.getPoReference());
        assertEquals("Thank you!\nSee you soon.", created.getNotes());
        assertEquals("Net 30", created.getTerms());
        assertEquals("https://pay.example.com/inv/4471", created.getPaymentLink());
        assertMoney("10", created.getDiscountPercent(), "discount %");
        assertMoney("8", created.getTaxPercent(), "tax %");
        assertEquals("USD", created.getCurrency());
        assertEquals("Northwind Traders", created.getBillTo().getName());
        assertEquals("1 Harbour St\nSydney", created.getBillTo().getAddress());
        assertEquals("ap@northwind.example", created.getBillTo().getEmail());
        assertNotNull(created.getIssuer().getName(), "issuer name defaults to the agency");
        assertEquals("12 Studio Lane", created.getIssuer().getAddress());
        assertEquals(List.of("Launch film — edit", "Teaser cut", "Rush fee"),
                created.getItems().stream().map(InvoiceResponse.InvoiceItemResponse::getDescription).toList());
        assertEquals(List.of(0, 1, 2), created.getItems().stream().map(InvoiceResponse.InvoiceItemResponse::getSortOrder).toList());
        assertEquals(t1, created.getItems().get(0).getTaskId());
        assertNull(created.getItems().get(2).getTaskId());
        assertMoney("10", created.getItems().get(0).getDiscountPercent(), "line discount");
        assertEquals("Brand North", created.getItems().get(1).getGroupLabel());

        // The admin's list reads back the very same sheet.
        InvoiceResponse listed = invoiceService.getClientInvoices(f.adminId(), f.workspaceId(), f.clientId()).stream()
                .filter(i -> i.getId().equals(created.getId())).findFirst().orElseThrow();
        assertEquals("Tax invoice", listed.getTitle());
        assertEquals(3, listed.getItems().size());
        assertEquals("Rush fee", listed.getItems().get(2).getDescription());
        assertMoney("300", listed.getDepositApplied(), "listed deposit");

        // The client portal sees the same sheet (whitelisted: no task ids, no internal fields).
        InvoicePortalQuery.InvoiceView view = invoicePortalQuery.findById(created.getId()).orElseThrow();
        PortalSnapshotResponse.PortalInvoice portal = portalInvoiceService.toPortalInvoice(view,
                invoicePortalQuery.findItemsByInvoiceIdIn(List.of(created.getId())));
        assertEquals("Tax invoice", portal.title());
        assertEquals("Payment due", portal.dueDateLabel());
        assertEquals("PO-4471", portal.poReference());
        assertEquals("Thank you!\nSee you soon.", portal.notes());
        assertEquals("https://pay.example.com/inv/4471", portal.paymentLink());
        assertMoney("110", portal.discountAmount(), "portal discount");
        assertMoney("79.2", portal.taxAmount(), "portal tax");
        assertMoney("300", portal.depositApplied(), "portal deposit");
        assertMoney("769.2", portal.totalDue(), "portal total");
        assertEquals(2, portal.currencyScale());
        assertEquals("Northwind Traders", portal.billTo().name());
        assertEquals("12 Studio Lane", portal.issuer().address());
        assertEquals(List.of("Launch film — edit", "Teaser cut", "Rush fee"),
                portal.items().stream().map(PortalSnapshotResponse.PortalInvoiceItem::description).toList());
        assertEquals("Brand North", portal.items().get(0).groupLabel());
        assertMoney("10", portal.items().get(0).discountPercent(), "portal line discount");

        // And the PDF the client downloads prints it.
        String text = pdfText(portalInvoiceService.loadForPdf(view));
        for (String expected : List.of("Tax invoice", "Northwind Traders", "1 Harbour St", "ap@northwind.example",
                "12 Studio Lane", "billing@lumen.example", "PAYMENT DUE", "PO-4471", "Brand North", "DISC.",
                "Subtotal", "USD1100.00", "Discount (10%)", "-USD110.00", "Tax (8%)", "USD79.20", "Less Deposit",
                "-USD300.00", "Total Due", "USD769.20", "NOTES", "See you soon.", "TERMS", "Net 30",
                "Pay online: https://pay.example.com/inv/4471", "Beneficiary: LUMEN LLC")) {
            assertTrue(text.contains(expected), "PDF lacks \"" + expected + "\":\n" + text);
        }
    }

    @Test
    void thePreRequestShape_withoutAnyEditorField_issuesExactlyAsBefore() {
        Fixture f = fixture("legacy", "50", "USD");
        String a = task(f, "100");
        String b = task(f, "33.334");
        CreateInvoiceRequest req = base(f).taskIds(List.of(a, b)).requestedDepositDeduction(new BigDecimal("20")).build();

        InvoicePreviewResponse preview = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), req);
        InvoiceResponse created = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), req);
        Invoice saved = row(created.getId());

        assertMoney("133.334", saved.getSubtotalAmount(), "subtotal = Σ task prices, unrounded as before");
        assertMoney("113.334", saved.getTotalDue(), "total due = subtotal − deposit");
        assertEquals(0, preview.getTotalDue().compareTo(saved.getTotalDue()));
        assertMoney("0", saved.getDiscountAmount(), "no discount");
        assertNull(saved.getDiscountPercent());
        assertMoney("0", saved.getTaxAmount(), "no tax");
        assertNull(saved.getTitle());
        assertNull(saved.getNotes());
        assertEquals(InvoiceStatus.SENT, saved.getStatus());
        assertTrue(saved.getInvoiceNumber().matches("INV-\\d{4}-[0-9A-F]{8}"), saved.getInvoiceNumber());
        assertEquals(List.of(a, b), created.getItems().stream().map(InvoiceResponse.InvoiceItemResponse::getTaskId).toList());
        assertEquals(List.of(1, 1), created.getItems().stream().map(InvoiceResponse.InvoiceItemResponse::getQuantity).toList());
        assertEquals(f.clientName(), created.getBillTo().getName(), "the client's name is frozen as BILL TO");
    }

    @Test
    void aPreV99Row_withEveryEditorColumnAtItsDefault_readsAndPrintsAsBefore() throws Exception {
        Fixture f = fixture("old");
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", \"issueDate\", \"subtotalAmount\", "
                        + "\"depositDeducted\", \"taxPercent\", \"taxAmount\", \"totalDue\", status, \"billingSnapshot\", \"updatedAt\", "
                        + "\"workspaceId\", \"profileId\", \"clientDepositDeducted\") VALUES (?, ?, ?, ?, now(), 300, 50, 0, 0, 250, "
                        + "'SENT', ?::jsonb, now(), ?, ?, 50)",
                id, "INV-OLD-" + id.substring(0, 8), f.clientId(), f.adminId(),
                "{\"issuerName\":\"Old Agency\",\"beneficiaryName\":\"ABC\",\"bankName\":\"VCB\",\"accountNumber\":\"1\","
                        + "\"swiftCode\":\"\",\"address\":\"\",\"currency\":\"USD\"}",
                f.workspaceId(), f.profileId());
        jdbc.update("INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", description, quantity, \"unitPrice\", amount) "
                + "VALUES (?, ?, 'Edit B', 1, 200, 200), (?, ?, 'Edit A', 1, 100, 100)", "b-" + id, id, "a-" + id, id);

        InvoiceResponse listed = invoiceService.getClientInvoices(f.adminId(), f.workspaceId(), f.clientId()).stream()
                .filter(i -> i.getId().equals(id)).findFirst().orElseThrow();
        assertNull(listed.getTitle());
        assertNull(listed.getBillTo(), "no BILL TO block was frozen before V99");
        assertMoney("0", listed.getDiscountAmount(), "discount column defaults to 0");
        assertMoney("50", listed.getDepositApplied(), "300 − 250");
        assertEquals(List.of("Edit A", "Edit B"),
                listed.getItems().stream().map(InvoiceResponse.InvoiceItemResponse::getDescription).toList(),
                "lines without a position keep their id order");

        InvoicePortalQuery.InvoiceView view = invoicePortalQuery.findById(id).orElseThrow();
        PortalSnapshotResponse.PortalInvoice portal = portalInvoiceService.toPortalInvoice(view,
                invoicePortalQuery.findItemsByInvoiceIdIn(List.of(id)));
        assertNull(portal.title());
        assertNull(portal.billTo());
        assertNull(portal.notes());
        assertMoney("50", portal.depositApplied(), "portal deposit row");
        assertNull(portal.items().get(0).groupLabel());

        String text = pdfText(portalInvoiceService.loadForPdf(view));
        assertTrue(text.contains("INVOICE") && text.contains("DUE DATE") && text.contains("Less Deposit")
                && text.contains("-USD50.00") && text.contains("Old Agency"), text);
        for (String absent : List.of("Tax", "Discount", "DISC.", "NOTES", "TERMS", "PO / REF", "Pay online")) {
            assertTrue(!text.contains(absent), "pre-V99 PDF prints no \"" + absent + "\":\n" + text);
        }
    }

    // ---- money rules -----------------------------------------------------------------------------------------------

    @Test
    void theDepositIsCappedAtTheAmountPayable_aZeroInvoiceStaysSent_voidRefundsWhatWasTaken() {
        Fixture f = fixture("cap", "200", "USD");
        // 100 − 50% = 50 payable; asked 80 of a 200 balance → 50 taken (not 80), 0 due.
        CreateInvoiceRequest req = base(f).taskIds(List.of(task(f, "100")))
                .discountPercent(new BigDecimal("50")).requestedDepositDeduction(new BigDecimal("80")).build();
        InvoicePreviewResponse preview = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), req);
        InvoiceResponse created = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), req);

        assertMoney("50", preview.getExpectedDepositDeduction(), "preview deposit capped at the payable");
        assertMoney("50", row(created.getId()).getClientDepositDeducted(), "deposit taken");
        assertMoney("0", row(created.getId()).getTotalDue(), "nothing due");
        assertMoney("150", balance(f), "200 − 50");
        assertEquals(InvoiceStatus.SENT, row(created.getId()).getStatus(), "a $0 invoice stays SENT");

        invoiceService.voidInvoice(f.adminId(), f.workspaceId(), created.getId());
        assertMoney("200", balance(f), "void refunds exactly what was taken");
        assertEquals(ErrorCode.FINANCE_INVOICE_VOID_NO_PAYMENT, codeOf(() -> paymentService.recordPayment(f.adminId(),
                f.workspaceId(), RecordPaymentRequest.builder().clientId(f.clientId()).invoiceId(created.getId())
                        .amount(BigDecimal.TEN).build())));
    }

    @Test
    void aFullyDiscountedInvoice_isZero_andStaysSent() {
        Fixture f = fixture("free");
        InvoiceResponse created = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f)
                .items(List.of(line(null, "Complimentary edit", 1, "120", null, null)))
                .discountAmount(new BigDecimal("120")).taxPercent(new BigDecimal("10")).build());
        assertMoney("0", created.getTotalDue(), "0 due");
        assertMoney("0", created.getTaxAmount(), "no tax on nothing");
        assertEquals("SENT", created.getStatus());
    }

    @Test
    void paidOnlyWhenPaymentsCoverTheDiscountedTaxedTotal() {
        Fixture f = fixture("paid");
        // 200 − 20 = 180; tax 10% = 18; owed 198.
        InvoiceResponse created = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f)
                .items(List.of(line(null, "Retainer", 1, "200", null, null)))
                .discountAmount(new BigDecimal("20")).taxPercent(new BigDecimal("10")).build());
        assertMoney("198", created.getTotalDue(), "owed");

        paymentService.recordPayment(f.adminId(), f.workspaceId(), RecordPaymentRequest.builder()
                .clientId(f.clientId()).invoiceId(created.getId()).amount(new BigDecimal("180")).build());
        assertEquals(InvoiceStatus.SENT, row(created.getId()).getStatus(), "180 of 198 is not paid");
        paymentService.recordPayment(f.adminId(), f.workspaceId(), RecordPaymentRequest.builder()
                .clientId(f.clientId()).invoiceId(created.getId()).amount(new BigDecimal("18")).build());
        assertEquals(InvoiceStatus.PAID, row(created.getId()).getStatus(), "198 of 198 is paid");
    }

    @Test
    void inDong_everyFigureIsWholeUnits() throws Exception {
        Fixture f = fixture("vnd", "0", "VND");
        InvoiceResponse created = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f)
                .items(List.of(line(null, "Edit", 3, "333333.5", null, null)))
                .taxPercent(new BigDecimal("8")).build());
        // 1,000,000.5 → 1,000,001; tax 8% = 80,000.08 → 80,000; due 1,080,001.
        assertMoney("1000001", created.getSubtotalAmount(), "subtotal");
        assertMoney("80000", created.getTaxAmount(), "tax");
        assertMoney("1080001", created.getTotalDue(), "total");
        assertEquals(0, created.getCurrencyScale());

        // Owner decision 2026-10-20: the code stays VND in the data; the PDF prints "đ" after the amount, dots every three.
        assertEquals("VND", created.getCurrency());
        assertEquals("VND", jdbc.queryForObject("SELECT \"billingSnapshot\"->>'currency' FROM \"Invoice\" WHERE id = ?",
                String.class, created.getId()));
        InvoicePortalQuery.InvoiceView view = invoicePortalQuery.findById(created.getId()).orElseThrow();
        assertEquals("VND", portalInvoiceService.toPortalInvoice(view, List.of()).currency());
        String text = pdfText(portalInvoiceService.loadForPdf(view));
        for (String expected : List.of("333.334 đ", "1.000.001 đ", "Tax (8%)", "80.000 đ", "1.080.001 đ")) {
            assertTrue(text.contains(expected), "PDF lacks \"" + expected + "\":\n" + text);
        }
        assertTrue(!text.contains("VND"), "no VND prefix any more:\n" + text);
    }

    /**
     * Owner decision 2026-10-20 — the agency's name fills itself in. An invoice created without an issuer name (an older web
     * app, an API call, the admin clearing the field) is frozen with the agency's name (Profile.name): the preview names it,
     * and the admin's list, the client portal and both PDF routes print it.
     */
    @Test
    void withoutAnIssuerName_theAgencysNameIsFrozen_andPrintedEverywhere() throws Exception {
        Fixture f = fixture("agency");
        String agency = profileRepository.findById(f.profileId()).orElseThrow().getName();
        CreateInvoiceRequest req = base(f).items(List.of(line(null, "Rush fee", 1, "50", null, null)))
                .issuer(CreateInvoiceRequest.Party.builder().name("   ").address("12 Studio Lane").build())
                .build();

        assertEquals(agency, invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), req).getDefaultIssuerName());
        InvoiceResponse created = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), req);
        assertEquals(agency, created.getIssuer().getName());
        assertEquals(agency, jdbc.queryForObject("SELECT \"billingSnapshot\"->>'issuerName' FROM \"Invoice\" WHERE id = ?",
                String.class, created.getId()));
        assertEquals(agency, invoiceService.getClientInvoices(f.adminId(), f.workspaceId(), f.clientId()).stream()
                .filter(i -> i.getId().equals(created.getId())).findFirst().orElseThrow().getIssuer().getName());

        InvoicePortalQuery.InvoiceView view = invoicePortalQuery.findById(created.getId()).orElseThrow();
        assertEquals(agency, portalInvoiceService.toPortalInvoice(view, List.of()).issuer().name());
        assertTrue(pdfText(portalInvoiceService.loadForPdf(view)).contains(agency), "portal PDF");
        byte[] adminPdf = invoicePdfService.generateInvoicePDF(f.adminId(), xyz.hustlytasker.finance.dto.request
                .GenerateInvoicePdfRequest.builder().workspaceId(f.workspaceId()).invoiceNumber(created.getInvoiceNumber())
                .build());
        String adminText = new PdfTextExtractor(new PdfReader(adminPdf)).getTextFromPage(1);
        assertTrue(adminText.contains(agency) && adminText.contains("12 Studio Lane"), "admin PDF:\n" + adminText);

        // An explicit name on the sheet wins over the agency's.
        InvoiceResponse named = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f)
                .items(List.of(line(null, "Grade", 1, "10", null, null)))
                .issuer(CreateInvoiceRequest.Party.builder().name("Lumen Films (trading name)").build()).build());
        assertEquals("Lumen Films (trading name)", named.getIssuer().getName());
    }

    @Test
    void aPeriodInvoice_stillTakesOnlyTasksOfThatPeriod_1608_andMayCarryFreeLines() {
        Fixture f = fixture("period");
        String oct = period(f, "October 2026");
        String nov = period(f, "November 2026");
        String inOct = task(f, "100", oct);
        String inNov = task(f, "100", nov);

        CreateInvoiceRequest mixed = base(f).payrollPeriodId(oct).taskIds(List.of(inOct, inNov))
                .items(List.of(line(inOct, "A", 1, "100", null, null), line(inNov, "B", 1, "100", null, null))).build();
        assertEquals(ErrorCode.FINANCE_TASK_PERIOD_MISMATCH,
                codeOf(() -> invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), mixed)));
        assertEquals(ErrorCode.FINANCE_TASK_PERIOD_MISMATCH,
                codeOf(() -> invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), mixed)));
        assertEquals(0L, invoicesOf(f), "nothing written");
        assertEquals(InvoiceTaskStatus.UNBILLED, taskState(inOct));

        InvoiceResponse ok = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f).payrollPeriodId(oct)
                .taskIds(List.of(inOct))
                .items(List.of(line(inOct, "A", 1, "120", null, null), line(null, "Travel", 1, "30", null, null))).build());
        assertEquals(oct, ok.getPayrollPeriodId());
        assertMoney("150", ok.getSubtotalAmount(), "edited task price + free line");

        // An invoice of free lines only, with no period: allowed; no task claimed.
        InvoiceResponse free = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f)
                .items(List.of(line(null, "Consulting", 2, "75", null, null))).build());
        assertNull(free.getPayrollPeriodId());
        assertMoney("150", free.getTotalDue(), "2 × 75");
        assertEquals(InvoiceTaskStatus.UNBILLED, taskState(inNov));
    }

    // ---- errors ----------------------------------------------------------------------------------------------------

    @Test
    void theEditorErrors_areRaisedByPreviewAndCreateAlike_andNothingIsWritten() {
        Fixture f = fixture("err");
        String t = task(f, "100");
        String other = task(f, "100");

        assertEquals(ErrorCode.FINANCE_INVOICE_NO_LINES, codeOf(() -> invoiceService.createInvoiceRecord(f.adminId(),
                f.workspaceId(), base(f).taskIds(List.of()).build())));
        assertEquals(ErrorCode.FINANCE_INVOICE_NO_LINES, codeOf(() -> invoiceService.calculateInvoicePreview(f.adminId(),
                f.workspaceId(), base(f).items(List.of()).build())));

        CreateInvoiceRequest notSelected = base(f).taskIds(List.of(t)).items(List.of(line(other, "x", 1, "1", null, null)))
                .build();
        AppException lineError = assertThrows(AppException.class,
                () -> invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), notSelected));
        assertEquals(ErrorCode.FINANCE_INVOICE_LINE_INVALID, lineError.getErrorCode());
        assertEquals(Set.of("items[0].taskId"), lineError.getFieldErrors().keySet());

        CreateInvoiceRequest bigDiscount = base(f).items(List.of(line(null, "x", 1, "10", null, null)))
                .discountAmount(new BigDecimal("10.01")).build();
        assertEquals(ErrorCode.FINANCE_INVOICE_DISCOUNT_TOO_LARGE,
                codeOf(() -> invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), bigDiscount)));

        // Field problems: the preview lists them next to the figures; create refuses with the first one.
        CreateInvoiceRequest malformed = base(f).taskIds(List.of(t)).items(List.of(line(t, "x", 1, "100", null, null)))
                .paymentLink("javascript:alert(1)").dueDate(LocalDateTime.now().minusDays(2))
                .billTo(CreateInvoiceRequest.Party.builder().email("nope").build()).build();
        InvoicePreviewResponse preview = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), malformed);
        assertEquals(List.of("paymentLink", "billTo.email", "dueDate"),
                preview.getIssues().stream().map(InvoicePreviewResponse.Issue::getField).toList());
        assertEquals(List.of(1633, 1633, 1631), preview.getIssues().stream().map(InvoicePreviewResponse.Issue::getCode).toList());
        assertMoney("100", preview.getTotalDue(), "the figures are still computed");
        AppException fieldError = assertThrows(AppException.class,
                () -> invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), malformed));
        assertEquals(ErrorCode.FINANCE_INVOICE_FIELD_INVALID, fieldError.getErrorCode());
        assertEquals(Set.of("paymentLink"), fieldError.getFieldErrors().keySet());

        // Unknown billing profile / a task of another client: issues of the preview, the same codes from create.
        CreateInvoiceRequest noProfile = base(f).billingProfileId("missing").taskIds(List.of(t)).build();
        assertEquals(List.of("billingProfileId"), invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(),
                noProfile).getIssues().stream().map(InvoicePreviewResponse.Issue::getField).toList());
        assertEquals(ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND,
                codeOf(() -> invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), noProfile)));

        assertEquals(0L, invoicesOf(f), "no error wrote anything");
        assertEquals(InvoiceTaskStatus.UNBILLED, taskState(t));
    }

    @Test
    void aCustomNumber_isKept_andOneAlreadyUsedIs1629() {
        Fixture f = fixture("num");
        String number = "LUM-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        InvoiceResponse first = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f)
                .invoiceNumber(" " + number + " ").items(List.of(line(null, "x", 1, "10", null, null))).build());
        assertEquals(number, first.getInvoiceNumber());

        CreateInvoiceRequest again = base(f).invoiceNumber(number).items(List.of(line(null, "y", 1, "10", null, null))).build();
        InvoicePreviewResponse preview = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), again);
        assertEquals(List.of("invoiceNumber"), preview.getIssues().stream().map(InvoicePreviewResponse.Issue::getField).toList());
        assertEquals(1629, preview.getIssues().getFirst().getCode());
        assertEquals(ErrorCode.FINANCE_INVOICE_NUMBER_TAKEN,
                codeOf(() -> invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), again)));
        assertEquals(1L, invoicesOf(f));
    }

    @Test
    void aBackDatedInvoice_stillCountsInTheMonthItWasCreated() {
        Fixture f = fixture("quota");
        LocalDate first = LocalDate.now().withDayOfMonth(1);
        long before = invoiceRepository.countIssuedBetween(List.of(f.workspaceId()), first.atStartOfDay(),
                first.plusMonths(1).atStartOfDay(), InvoiceStatus.DRAFT);
        invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), base(f)
                .issueDate(first.minusDays(10).atStartOfDay())
                .items(List.of(line(null, "Last month's work", 1, "10", null, null))).build());
        long after = invoiceRepository.countIssuedBetween(List.of(f.workspaceId()), first.atStartOfDay(),
                first.plusMonths(1).atStartOfDay(), InvoiceStatus.DRAFT);
        assertEquals(before + 1, after, "the invoice counts in this month's quota although it is dated last month");
    }

    // ---- HTTP: error bodies, idempotency, the preview PDF ----------------------------------------------------------

    private MockHttpServletResponse postJson(Fixture f, String path, String key, Object body) throws Exception {
        return postRaw(f, path, key, objectMapper.writeValueAsString(body));
    }

    private MockHttpServletResponse postRaw(Fixture f, String path, String key, String json) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/workspaces/" + f.workspaceId() + path)
                .with(csrf())
                .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(
                        f.admin().getId(), f.admin().getRole().name(), f.admin().getSessionVersion()))
                .contentType(MediaType.APPLICATION_JSON).content(json);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private static int code(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }

    private static String dataId(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.data.id");
    }

    private static Map<String, Object> body(Fixture f, List<String> taskIds, List<Map<String, Object>> items,
                                            String deposit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientId", f.clientId());
        body.put("billingProfileId", f.billingProfileId());
        body.put("requestedDepositDeduction", new BigDecimal(deposit));
        if (taskIds != null) {
            body.put("taskIds", taskIds);
        }
        if (items != null) {
            body.put("items", items);
        }
        return body;
    }

    private static Map<String, Object> item(String taskId, String description, int qty, String price) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("taskId", taskId);
        item.put("description", description);
        item.put("quantity", qty);
        item.put("unitPrice", new BigDecimal(price));
        return item;
    }

    @Test
    void anErrorAboutOneField_carriesItInTheBody_likeABeanValidationError() throws Exception {
        Fixture f = fixture("http");
        Map<String, Object> bad = body(f, null, List.of(item(null, "x", 1, "10")), "0");
        bad.put("paymentLink", "ftp://example.com/pay");
        MockHttpServletResponse field = postJson(f, "/finance/invoices", null, bad);
        assertEquals(400, field.getStatus(), field.getContentAsString());
        assertEquals(1633, code(field));
        String fieldMessage = JsonPath.read(field.getContentAsString(), "$.data.paymentLink");
        assertEquals(ErrorCode.FINANCE_INVOICE_FIELD_INVALID.getMessage(), fieldMessage);

        Map<String, Object> negative = body(f, null, List.of(item(null, "x", 1, "-5")), "0");
        MockHttpServletResponse bean = postJson(f, "/finance/invoices", null, negative);
        assertEquals(400, bean.getStatus(), bean.getContentAsString());
        String beanMessage = JsonPath.read(bean.getContentAsString(), "$.data['items[0].unitPrice']");
        assertNotNull(beanMessage);

        MockHttpServletResponse noLines = postJson(f, "/finance/invoices", null, body(f, List.of(), List.of(), "0"));
        assertEquals(400, noLines.getStatus(), noLines.getContentAsString());
        assertEquals(1628, code(noLines));
        assertEquals(0L, invoicesOf(f));
    }

    @Test
    void oneCreateSubmissionWithAKey_isOneInvoice_anotherBodyIs1634() throws Exception {
        Fixture f = fixture("idem", "100", "USD");
        String t = task(f, "300");
        String key = "inv-" + UUID.randomUUID();
        Map<String, Object> body = body(f, List.of(t), List.of(item(t, "Edit", 1, "300")), "40");

        MockHttpServletResponse first = postJson(f, "/finance/invoices", key, body);
        MockHttpServletResponse retry = postJson(f, "/finance/invoices", key, body);
        assertEquals(200, first.getStatus(), first.getContentAsString());
        assertEquals(200, retry.getStatus(), retry.getContentAsString());
        String id = dataId(first);
        assertEquals(id, dataId(retry), "the retry answers with the same invoice");
        assertEquals(1L, invoicesOf(f));
        assertMoney("60", balance(f), "the deposit is taken once");

        Map<String, Object> other = body(f, List.of(t), List.of(item(t, "Edit (changed)", 1, "300")), "40");
        MockHttpServletResponse reused = postJson(f, "/finance/invoices", key, other);
        assertEquals(409, reused.getStatus(), reused.getContentAsString());
        assertEquals(1634, code(reused));
        assertEquals(1L, invoicesOf(f));

        // Without a key every call is an invoice, as before (here the second is refused because the task is billed).
        Map<String, Object> free = body(f, null, List.of(item(null, "Consulting", 1, "10")), "0");
        assertEquals(200, postJson(f, "/finance/invoices", null, free).getStatus());
        assertEquals(200, postJson(f, "/finance/invoices", null, free).getStatus());
        assertEquals(3L, invoicesOf(f));
    }

    @Test
    void concurrentCreatesWithOneKey_exactlyOneInvoice_everyCallerGetsIt() throws Exception {
        Fixture f = fixture("race", "100", "USD");
        String key = "inv-" + UUID.randomUUID();
        Map<String, Object> body = body(f, null, List.of(item(null, "Retainer", 1, "250")), "100");

        List<MockHttpServletResponse> responses = race(6, () -> postJson(f, "/finance/invoices", key, body));

        Set<String> ids = new HashSet<>();
        for (MockHttpServletResponse r : responses) {
            assertEquals(200, r.getStatus(), r.getContentAsString());
            ids.add(dataId(r));
        }
        assertEquals(1, ids.size(), "one winner: " + ids);
        assertEquals(1L, invoicesOf(f));
        assertMoney("0", balance(f), "the deposit is taken once");
    }

    /**
     * Final review 2026-10-19: twins with one key AND a custom number — the number index refuses the losers first (it is
     * checked before the key index); they must still get the winner, never "number taken" for an invoice that was created.
     */
    @Test
    void concurrentCreatesWithOneKey_andACustomNumber_exactlyOneInvoice_everyCallerGetsIt() throws Exception {
        Fixture f = fixture("racenum", "100", "USD");
        String t = task(f, "250");
        String key = "inv-" + UUID.randomUUID();
        String number = "RACE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Map<String, Object> body = body(f, List.of(t), List.of(item(t, "Brand film", 1, "250")), "100");
        body.put("invoiceNumber", number);

        List<MockHttpServletResponse> responses = race(8, () -> postJson(f, "/finance/invoices", key, body));

        Set<String> ids = new HashSet<>();
        for (MockHttpServletResponse r : responses) {
            assertEquals(200, r.getStatus(), r.getContentAsString());
            ids.add(dataId(r));
        }
        assertEquals(1, ids.size(), "one winner: " + ids);
        assertEquals(1L, invoicesOf(f));
        assertEquals(number, row(ids.iterator().next()).getInvoiceNumber());
        assertMoney("0", balance(f), "the deposit is taken once");

        // A number really taken (by another submission, another key) is still 1629, and writes nothing.
        String other = task(f, "10");
        Map<String, Object> taken = body(f, List.of(other), List.of(item(other, "Other", 1, "10")), "0");
        taken.put("invoiceNumber", number);
        MockHttpServletResponse refused = postJson(f, "/finance/invoices", "inv-" + UUID.randomUUID(), taken);
        assertEquals(409, refused.getStatus(), refused.getContentAsString());
        assertEquals(1629, code(refused));
        assertEquals(1L, invoicesOf(f));
        assertEquals(InvoiceTaskStatus.UNBILLED, taskState(other));
    }

    /**
     * Final review 2026-10-19 (cross-tenant deposit): an invoice of free lines selects no task, so nothing used to check that
     * the client is this agency's — an admin of agency A could bill agency B's client and take B's deposit. Now 1207 from
     * create and a clientId issue from the preview; nothing is written and B's balance is untouched.
     */
    @Test
    void aFreeLineInvoiceForAnotherAgencysClient_is1207_andItsDepositIsUntouched() throws Exception {
        Fixture a = fixture("tenantA");
        Fixture b = fixture("tenantB", "500", "USD");
        CreateInvoiceRequest attack = base(a).clientId(b.clientId()).requestedDepositDeduction(new BigDecimal("500"))
                .items(List.of(line(null, "Consulting", 1, "1000", null, null))).build();

        assertEquals(ErrorCode.FINANCE_CLIENT_NOT_FOUND,
                codeOf(() -> invoiceService.createInvoiceRecord(a.adminId(), a.workspaceId(), attack)));
        InvoicePreviewResponse preview = invoiceService.calculateInvoicePreview(a.adminId(), a.workspaceId(), attack);
        assertEquals(List.of("clientId"), preview.getIssues().stream().map(InvoicePreviewResponse.Issue::getField).toList());
        assertMoney("0", preview.getCurrentDepositBalance(), "the other agency's balance is never shown");
        assertMoney("0", preview.getExpectedDepositDeduction(), "nothing to take");

        Map<String, Object> http = body(a, null, List.of(item(null, "Consulting", 1, "1000")), "500");
        http.put("clientId", b.clientId());
        MockHttpServletResponse refused = postJson(a, "/finance/invoices", "inv-" + UUID.randomUUID(), http);
        assertEquals(404, refused.getStatus(), refused.getContentAsString());
        assertEquals(1207, code(refused));

        assertEquals(0L, invoicesOf(a));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM \"Invoice\" WHERE \"clientId\" = ?", Long.class,
                b.clientId()));
        assertMoney("500", balance(b), "agency B's deposit is untouched");
    }

    /**
     * Final review 2026-10-19: a short literal with an enormous exponent used to pass bean validation (it only compares
     * magnitudes) and make the arithmetic build a number with millions of digits. Refused at once now, on every route.
     */
    @Test
    void aNumberWithAbsurdDigits_is400AtOnce_onPreviewAndCreate() throws Exception {
        Fixture f = fixture("digits");
        String line = "{\"description\":\"x\",\"quantity\":1,\"unitPrice\":10,\"discountPercent\":1E-2000000}";
        String json = "{\"clientId\":" + f.clientId() + ",\"billingProfileId\":\"" + f.billingProfileId()
                + "\",\"requestedDepositDeduction\":0,\"items\":[" + line + "]}";
        long started = System.nanoTime();
        MockHttpServletResponse preview = postRaw(f, "/finance/invoice-preview", null, json);
        MockHttpServletResponse create = postRaw(f, "/finance/invoices", null, json);
        String taxJson = "{\"clientId\":" + f.clientId() + ",\"billingProfileId\":\"" + f.billingProfileId()
                + "\",\"requestedDepositDeduction\":1E-2000000,\"taxPercent\":1E-2000000,\"items\":["
                + "{\"description\":\"x\",\"quantity\":1,\"unitPrice\":10}]}";
        MockHttpServletResponse tax = postRaw(f, "/finance/invoice-preview", null, taxJson);
        long ms = (System.nanoTime() - started) / 1_000_000;

        assertEquals(400, preview.getStatus(), preview.getContentAsString());
        assertNotNull(JsonPath.read(preview.getContentAsString(), "$.data['items[0].discountPercent']"));
        assertEquals(400, create.getStatus(), create.getContentAsString());
        assertEquals(400, tax.getStatus(), tax.getContentAsString());
        assertTrue(ms < 5_000, "refused at once, took " + ms + " ms");
        assertEquals(0L, invoicesOf(f));
    }

    @Test
    void thePreviewPdf_isTheSheetAsTheClientWouldGetIt_stampedPreview_andWritesNothing() throws Exception {
        Fixture f = fixture("pdf");
        String t = task(f, "100");
        Map<String, Object> body = body(f, List.of(t), List.of(item(t, "Brand film", 2, "60")), "0");
        body.put("title", "Quote");
        body.put("notes", "Valid for 30 days");

        MockHttpServletResponse pdf = postJson(f, "/finance/invoice-preview/pdf", null, body);

        assertEquals(200, pdf.getStatus());
        assertEquals("application/pdf", pdf.getContentType());
        String text = new PdfTextExtractor(new PdfReader(pdf.getContentAsByteArray())).getTextFromPage(1);
        for (String expected : List.of("Quote", "DRAFT", "Brand film", "USD120.00", "Valid for 30 days",
                "Beneficiary: LUMEN LLC", f.clientName())) {
            assertTrue(text.contains(expected), "preview PDF lacks \"" + expected + "\":\n" + text);
        }
        assertEquals(0L, invoicesOf(f));
        assertEquals(InvoiceTaskStatus.UNBILLED, taskState(t));
    }

    private static List<MockHttpServletResponse> race(int callers, Callable<MockHttpServletResponse> call)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<MockHttpServletResponse> out = new ArrayList<>();
            for (Future<MockHttpServletResponse> future : futures) {
                out.add(future.get(60, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
