package xyz.hustlytasker.finance;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.request.RecordPaymentRequest;
import xyz.hustlytasker.finance.dto.response.InvoicePreviewResponse;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.dto.response.PaymentResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.entity.Payment;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.repository.PaymentRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.finance.service.PaymentService;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.portal.service.PortalInvoiceService;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QA R1 VQ-01 + VQ-02 (2026-10-09), real Postgres.
 *
 * <p><b>VQ-01</b> — an invoice that uses the client's deposit charges only what is left: {@code totalDue = subtotal −
 * deposit ACTUALLY deducted}, the deduction being {@code max(0, min(requested, balance, subtotal))}; the preview shows the
 * same figures create saves; the portal reader and the invoice PDF data read the net total; void refunds the actual
 * deduction only.
 *
 * <p><b>VQ-02</b> — the invoice status follows the sum of its payments (PAID iff sum ≥ totalDue), a VOID invoice refuses
 * payments with nothing saved, deleting a payment recomputes the status, and payments/void on the same invoice serialize
 * on the {@code "finance:invoice:"} advisory lock (two concurrent partial payments that together cover the total end
 * PAID with both rows kept).
 *
 * <p><b>QA R1 review (2026-10-09)</b> — void refuses an invoice that still carries payments; PAID is judged against the
 * amount actually owed (pre-VQ-01 rows net of their deposit, rounded to cents) and needs something owed or paid (a $0 invoice
 * with no payment is SENT, as at creation); rows the old VQ-02 bug flipped from VOID to PAID take no payment, are not
 * reopened by a delete and are never refunded twice.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class FinanceInvoiceTotalsAndPaymentsIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private InvoiceService invoiceService;
    @Autowired private PaymentService paymentService;
    @Autowired private InvoicePortalQuery invoicePortalQuery;
    @Autowired private PortalInvoiceService portalInvoiceService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private BillingProfileRepository billingProfileRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private JdbcTemplate jdbc;

    private record Fixture(String adminId, String workspaceId, String profileId, String billingProfileId) {
    }

    private Fixture fixture(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Profile profile = profileRepository.save(Profile.builder().name("VQ_" + tag + "_" + suffix).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("VQWS_" + tag + "_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("vq_" + tag + "_" + suffix)
                .email("vq_" + tag + "_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        BillingProfile bp = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("ABC").bankName("VCB").accountNumber("123").currency("USD")
                .profileId(profile.getId()).build());
        return new Fixture(admin.getId(), ws.getId(), profile.getId(), bp.getId());
    }

    /** Raw JDBC — Client has no Java INSERT path (same precedent as the other Finance*IntegrationTest classes). */
    private Integer client(Fixture f, BigDecimal depositBalance) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', ?, now()) RETURNING id",
                Integer.class, "VQClient_" + UUID.randomUUID(), f.profileId(), depositBalance);
    }

    private String task(Fixture f, Integer clientId, BigDecimal price) {
        return taskRepository.save(Task.builder().title("VQ task " + UUID.randomUUID()).workspaceId(f.workspaceId())
                .clientId(clientId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(price)
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build()).getId();
    }

    private CreateInvoiceRequest request(Fixture f, Integer clientId, List<String> taskIds, BigDecimal deposit) {
        return CreateInvoiceRequest.builder().clientId(clientId).taskIds(taskIds)
                .billingProfileId(f.billingProfileId()).requestedDepositDeduction(deposit).build();
    }

    private BigDecimal balance(Integer clientId) {
        return clientRepository.findById(clientId).orElseThrow().getDepositBalance();
    }

    private Invoice reload(String invoiceId) {
        return invoiceRepository.findById(invoiceId).orElseThrow();
    }

    private static void assertMoney(String expected, BigDecimal actual, String message) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), message + " (was " + actual + ")");
    }

    private PaymentResponse pay(Fixture f, Integer clientId, String invoiceId, String amount) {
        return paymentService.recordPayment(f.adminId(), f.workspaceId(), RecordPaymentRequest.builder()
                .clientId(clientId).invoiceId(invoiceId).amount(new BigDecimal(amount)).build());
    }

    private InvoiceResponse invoiceOf(Fixture f, Integer clientId, String price) {
        return invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, clientId, List.of(task(f, clientId, new BigDecimal(price))), BigDecimal.ZERO));
    }

    // ---- VQ-01 ------------------------------------------------------------------------------------------------------

    @Test
    void depositReducesTotalDue_previewMatchesCreate_portalAndPdfReadNetTotal_voidRefundsActual() {
        Fixture f = fixture("dep");
        Integer clientId = client(f, new BigDecimal("80"));

        // A — request below the balance: 300 subtotal, 50 deposit -> 250 due, balance 80 -> 30.
        CreateInvoiceRequest reqA = request(f, clientId,
                List.of(task(f, clientId, new BigDecimal("100")), task(f, clientId, new BigDecimal("200"))),
                new BigDecimal("50"));
        InvoicePreviewResponse previewA = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), reqA);
        InvoiceResponse createdA = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), reqA);
        Invoice rowA = reload(createdA.getId());
        assertMoney("50", previewA.getExpectedDepositDeduction(), "A preview deposit");
        assertMoney("250", previewA.getTotalDue(), "A preview total");
        assertMoney("250", rowA.getTotalDue(), "A saved total = 300 - 50");
        assertMoney("50", rowA.getClientDepositDeducted(), "A actual deduction");
        assertMoney("50", rowA.getDepositDeducted(), "A requested deduction");
        assertMoney("300", rowA.getSubtotalAmount(), "A subtotal");
        assertMoney("30", balance(clientId), "balance after A");

        // Portal list/detail and the invoice PDF read the saved row — the net total, not the subtotal.
        InvoicePortalQuery.InvoiceView view = invoicePortalQuery.findById(createdA.getId()).orElseThrow();
        assertMoney("250", view.totalDue(), "portal view total");
        assertMoney("250", portalInvoiceService.toPortalInvoice(view, List.of()).totalDue(), "portal DTO total");
        assertMoney("250", portalInvoiceService.loadForPdf(view).totalDue(), "PDF total");
        assertMoney("300", portalInvoiceService.loadForPdf(view).subtotal(), "PDF subtotal");

        // B — request above the balance (and above the subtotal): min(500, 30, 40) = 30 -> 10 due, balance 0.
        CreateInvoiceRequest reqB = request(f, clientId, List.of(task(f, clientId, new BigDecimal("40"))),
                new BigDecimal("500"));
        InvoicePreviewResponse previewB = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), reqB);
        InvoiceResponse createdB = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), reqB);
        assertMoney("30", previewB.getExpectedDepositDeduction(), "B preview deposit");
        assertEquals(0, previewB.getTotalDue().compareTo(reload(createdB.getId()).getTotalDue()), "B preview == create");
        assertMoney("30", reload(createdB.getId()).getClientDepositDeducted(), "B actual deduction");
        assertMoney("10", reload(createdB.getId()).getTotalDue(), "B total = 40 - 30");
        assertMoney("0", balance(clientId), "balance after B");

        // Void B refunds the 30 actually taken, never the 500 requested.
        invoiceService.voidInvoice(f.adminId(), f.workspaceId(), createdB.getId());
        assertMoney("30", balance(clientId), "balance after voiding B");

        // C — request above the subtotal with a large balance: only the subtotal (120) is taken, 0 due.
        Integer richClient = client(f, new BigDecimal("1000"));
        CreateInvoiceRequest reqC = request(f, richClient, List.of(task(f, richClient, new BigDecimal("120"))),
                new BigDecimal("500"));
        InvoicePreviewResponse previewC = invoiceService.calculateInvoicePreview(f.adminId(), f.workspaceId(), reqC);
        InvoiceResponse createdC = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(), reqC);
        assertMoney("120", previewC.getExpectedDepositDeduction(), "C preview deposit capped at subtotal");
        assertMoney("0", previewC.getTotalDue(), "C preview total");
        assertMoney("120", reload(createdC.getId()).getClientDepositDeducted(), "C actual deduction capped at subtotal");
        assertMoney("0", reload(createdC.getId()).getTotalDue(), "C total never negative");
        assertMoney("880", balance(richClient), "no deposit taken beyond the invoice");
        invoiceService.voidInvoice(f.adminId(), f.workspaceId(), createdC.getId());
        assertMoney("1000", balance(richClient), "void C refunds exactly 120");

        // D — zero deposit: total due = subtotal, balance untouched.
        InvoiceResponse createdD = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, clientId, List.of(task(f, clientId, new BigDecimal("60"))), BigDecimal.ZERO));
        assertMoney("60", reload(createdD.getId()).getTotalDue(), "D total = subtotal");
        assertMoney("30", balance(clientId), "balance after D");
    }

    // ---- VQ-02 ------------------------------------------------------------------------------------------------------

    @Test
    void paymentStatusFollowsSumOfPayments_partialFullDeleteOverpay() {
        Fixture f = fixture("pay");
        Integer clientId = client(f, BigDecimal.ZERO);
        String invoiceId = invoiceOf(f, clientId, "100").getId();
        assertEquals(InvoiceStatus.SENT, reload(invoiceId).getStatus());

        pay(f, clientId, invoiceId, "30");
        assertEquals(InvoiceStatus.SENT, reload(invoiceId).getStatus(), "30 of 100 is not paid");

        PaymentResponse second = pay(f, clientId, invoiceId, "70");
        assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus(), "30 + 70 covers 100");

        paymentService.deletePayment(f.adminId(), f.workspaceId(), second.getId());
        assertEquals(InvoiceStatus.SENT, reload(invoiceId).getStatus(), "deleting the 70 drops the sum to 30");

        pay(f, clientId, invoiceId, "120");
        assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus(), "overpayment stays PAID");
        assertMoney("150", paymentRepository.sumAmountByWorkspaceIdAndInvoiceId(f.workspaceId(), invoiceId), "sum kept");
    }

    // QA R1 review (2026-10-09): a part-paid invoice stays SENT since VQ-02, so void must refuse it while it carries a
    // payment (1211, same code as PAID) — otherwise the deposit is refunded, the tasks go back to UNBILLED for re-billing at
    // full price and the payment is left on a VOID invoice. Delete the payment first, then void; a VOID invoice then
    // refuses payments with nothing saved.
    @Test
    void voidInvoice_refusedWhilePaymentsExist_thenVoidRefusesPayments_nothingSaved() {
        Fixture f = fixture("void");
        Integer clientId = client(f, new BigDecimal("20"));
        String invoiceId = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, clientId, List.of(task(f, clientId, new BigDecimal("50"))), new BigDecimal("20"))).getId();
        PaymentResponse partial = pay(f, clientId, invoiceId, "10");
        assertEquals(InvoiceStatus.SENT, reload(invoiceId).getStatus(), "10 of 30 owed is not paid");
        assertMoney("0", balance(clientId), "deposit taken");

        AppException refused = assertThrows(AppException.class,
                () -> invoiceService.voidInvoice(f.adminId(), f.workspaceId(), invoiceId));

        assertEquals(ErrorCode.FINANCE_INVOICE_ALREADY_PAID, refused.getErrorCode());
        assertEquals(InvoiceStatus.SENT, reload(invoiceId).getStatus());
        assertEquals(invoiceId, paymentRepository.findById(partial.getId()).orElseThrow().getInvoiceId(), "payment kept");
        assertEquals(1L, tasksOnInvoice(invoiceId), "task still billed on this invoice");
        assertMoney("0", balance(clientId), "no refund on a refused void");

        paymentService.deletePayment(f.adminId(), f.workspaceId(), partial.getId());
        invoiceService.voidInvoice(f.adminId(), f.workspaceId(), invoiceId);
        assertEquals(InvoiceStatus.VOID, reload(invoiceId).getStatus());
        assertMoney("20", balance(clientId), "void refunds the deposit once the payment is gone");
        long paymentsBefore = paymentRepository.count();

        AppException ex = assertThrows(AppException.class, () -> pay(f, clientId, invoiceId, "40"));

        assertEquals(ErrorCode.FINANCE_INVOICE_VOID_NO_PAYMENT, ex.getErrorCode());
        assertEquals(paymentsBefore, paymentRepository.count(), "no payment row saved for a VOID invoice");
        assertEquals(InvoiceStatus.VOID, reload(invoiceId).getStatus());

        // A payment row left on a VOID invoice by the pre-fix code: deleting it never recomputes the VOID invoice.
        Payment legacy = paymentRepository.save(Payment.builder().clientId(clientId).workspaceId(f.workspaceId())
                .profileId(f.profileId()).invoiceId(invoiceId).amount(new BigDecimal("10"))
                .paidAt(java.time.LocalDateTime.now()).build());
        paymentService.deletePayment(f.adminId(), f.workspaceId(), legacy.getId());
        assertEquals(InvoiceStatus.VOID, reload(invoiceId).getStatus(), "a VOID invoice is never recomputed");
    }

    // ---- QA R1 review (2026-10-09): zero-due rule, pre-VQ-01 rows, rows the old VQ-02 bug flipped, cents ---------------

    // The deposit covers the whole invoice ($0 due): born SENT, and SENT again after a payment is recorded and deleted —
    // the status follows the figures, not the history — so it can still be voided and its deposit refunded.
    @Test
    void zeroDueInvoice_createPayDeleteVoid_statusFollowsTheFigures_depositRefunded() {
        Fixture f = fixture("zero");
        Integer clientId = client(f, new BigDecimal("1000"));
        String invoiceId = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, clientId, List.of(task(f, clientId, new BigDecimal("120"))), new BigDecimal("120"))).getId();
        assertMoney("0", reload(invoiceId).getTotalDue(), "zero due");
        assertEquals(InvoiceStatus.SENT, reload(invoiceId).getStatus(), "at creation");

        PaymentResponse p = pay(f, clientId, invoiceId, "1");
        assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus(), "an overpayment is paid");
        paymentService.deletePayment(f.adminId(), f.workspaceId(), p.getId());
        assertEquals(InvoiceStatus.SENT, reload(invoiceId).getStatus(), "zero due, zero paid: same status as at creation");

        invoiceService.voidInvoice(f.adminId(), f.workspaceId(), invoiceId);
        assertEquals(InvoiceStatus.VOID, reload(invoiceId).getStatus());
        assertMoney("1000", balance(clientId), "deposit refunded");
    }

    // Issued before VQ-01: totalDue = subtotal (300) although 50 of deposit was taken. The client pays what it owes (250)
    // -> PAID; deleting a mistaken duplicate payment keeps it PAID.
    @Test
    void preVq01DepositInvoice_payingTheNetAmountIsPaid_deletingADuplicateKeepsPaid() {
        Fixture f = fixture("legacy");
        Integer clientId = client(f, new BigDecimal("50"));
        String invoiceId = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, clientId, List.of(task(f, clientId, new BigDecimal("300"))), new BigDecimal("50"))).getId();
        jdbc.update("UPDATE \"Invoice\" SET \"totalDue\" = \"subtotalAmount\" WHERE id = ?", invoiceId); // pre-fix row

        pay(f, clientId, invoiceId, "250");
        assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus(), "300 - 50 deposit = 250 paid");

        PaymentResponse duplicate = pay(f, clientId, invoiceId, "250");
        paymentService.deletePayment(f.adminId(), f.workspaceId(), duplicate.getId());
        assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus(), "deleting the duplicate keeps it paid");
        assertMoney("300", reload(invoiceId).getTotalDue(), "the stored figure is left as it is (no data fix)");
    }

    // Row the old VQ-02 bug produced: voided (deposit 40 refunded, task released), then a payment flipped it VOID -> PAID.
    // It is void in fact: no new payment, deleting its payment does not reopen it, and it is never refunded twice.
    @Test
    void invoiceTheOldBugFlippedFromVoidToPaid_neverRefundedTwice() {
        Fixture f = fixture("flipped");
        Integer clientId = client(f, new BigDecimal("40"));
        String invoiceId = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, clientId, List.of(task(f, clientId, new BigDecimal("100"))), new BigDecimal("40"))).getId();
        invoiceService.voidInvoice(f.adminId(), f.workspaceId(), invoiceId);
        assertMoney("40", balance(clientId), "first void refunds 40");
        Payment old = paymentRepository.save(Payment.builder().clientId(clientId).workspaceId(f.workspaceId())
                .profileId(f.profileId()).invoiceId(invoiceId).amount(new BigDecimal("10"))
                .paidAt(java.time.LocalDateTime.now()).build());
        jdbc.update("UPDATE \"Invoice\" SET status = 'PAID' WHERE id = ?", invoiceId); // what the pre-fix code did

        AppException refused = assertThrows(AppException.class, () -> pay(f, clientId, invoiceId, "5"));
        assertEquals(ErrorCode.FINANCE_INVOICE_VOID_NO_PAYMENT, refused.getErrorCode());

        paymentService.deletePayment(f.adminId(), f.workspaceId(), old.getId());
        assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus(), "not recomputed to SENT");
        assertThrows(AppException.class, () -> invoiceService.voidInvoice(f.adminId(), f.workspaceId(), invoiceId));
        assertMoney("40", balance(clientId), "no second refund");

        // Even if such a row reached SENT (e.g. reopened before this guard), a void puts it back to VOID without a refund.
        jdbc.update("UPDATE \"Invoice\" SET status = 'SENT' WHERE id = ?", invoiceId);
        invoiceService.voidInvoice(f.adminId(), f.workspaceId(), invoiceId);
        assertEquals(InvoiceStatus.VOID, reload(invoiceId).getStatus());
        assertMoney("40", balance(clientId), "the 40 deposit is refunded once only");
    }

    // Task prices have no scale limit (33.334 via API/MCP); the UI pays in cents: $33.33 settles it.
    @Test
    void subCentTotal_paidAtTheCentAmount() {
        Fixture f = fixture("cents");
        Integer clientId = client(f, BigDecimal.ZERO);
        String invoiceId = invoiceOf(f, clientId, "33.334").getId();

        pay(f, clientId, invoiceId, "33.33");

        assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus());
    }

    private long tasksOnInvoice(String invoiceId) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Task\" WHERE \"invoiceId\" = ?", Long.class, invoiceId);
    }

    @Test
    void twoConcurrentPartialPaymentsCoveringTheTotal_endPaid_bothRowsKept() throws Exception {
        Fixture f = fixture("race");
        Integer clientId = client(f, BigDecimal.ZERO);
        for (int round = 0; round < 3; round++) {
            String invoiceId = invoiceOf(f, clientId, "100").getId();

            List<Object> outcomes = runConcurrently(
                    () -> pay(f, clientId, invoiceId, "50"),
                    () -> pay(f, clientId, invoiceId, "50"));

            assertTrue(outcomes.stream().allMatch(o -> o instanceof PaymentResponse), "both payments succeed: " + outcomes);
            List<Payment> rows = paymentRepository.findByWorkspaceIdAndClientId(f.workspaceId(), clientId).stream()
                    .filter(p -> invoiceId.equals(p.getInvoiceId())).toList();
            assertEquals(2, rows.size(), "both payment rows kept");
            assertEquals(InvoiceStatus.PAID, reload(invoiceId).getStatus(),
                    "round " + round + ": 50 + 50 committed concurrently must end PAID, not SENT from a stale sum");
        }
    }

    // A full payment and a void racing on the same invoice serialize on the same lock: either the payment wins (invoice
    // PAID, void refused as already paid) or the void wins (invoice VOID, payment refused, no row) — never a VOID invoice
    // carrying a payment recorded after it was voided, never a PAID-then-VOID mix.
    @Test
    void fullPaymentRacingVoid_exactlyOneWins_consistently() throws Exception {
        Fixture f = fixture("payvoid");
        Integer clientId = client(f, BigDecimal.ZERO);
        for (int round = 0; round < 3; round++) {
            String invoiceId = invoiceOf(f, clientId, "100").getId();

            List<Object> outcomes = runConcurrently(
                    () -> pay(f, clientId, invoiceId, "100"),
                    () -> invoiceService.voidInvoice(f.adminId(), f.workspaceId(), invoiceId));

            Object payOutcome = outcomes.get(0);
            Object voidOutcome = outcomes.get(1);
            List<Payment> rows = paymentRepository.findByWorkspaceIdAndClientId(f.workspaceId(), clientId).stream()
                    .filter(p -> invoiceId.equals(p.getInvoiceId())).toList();
            InvoiceStatus status = reload(invoiceId).getStatus();
            if (payOutcome instanceof PaymentResponse) {
                assertEquals(InvoiceStatus.PAID, status, "payment won: " + outcomes);
                assertTrue(voidOutcome instanceof AppException ae
                        && ae.getErrorCode() == ErrorCode.FINANCE_INVOICE_ALREADY_PAID, "void must be refused: " + outcomes);
                assertEquals(1, rows.size());
            } else {
                assertTrue(payOutcome instanceof AppException ae
                        && ae.getErrorCode() == ErrorCode.FINANCE_INVOICE_VOID_NO_PAYMENT, "payment refused: " + outcomes);
                assertTrue(voidOutcome instanceof InvoiceResponse, "void won: " + outcomes);
                assertEquals(InvoiceStatus.VOID, status);
                assertEquals(0, rows.size(), "no payment row on a voided invoice");
            }
        }
    }

    /** Runs the calls at the same instant; each slot holds the call's result or the exception it threw. */
    private static List<Object> runConcurrently(Callable<?>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<?> call : calls) {
                futures.add(pool.submit(() -> {
                    gate.await();
                    try {
                        return call.call();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            gate.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdown();
        }
    }
}
