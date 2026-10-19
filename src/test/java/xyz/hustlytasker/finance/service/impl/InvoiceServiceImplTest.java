package xyz.hustlytasker.finance.service.impl;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientBillingService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.response.InvoicePreviewResponse;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.dto.response.UnbilledTaskResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.repository.InvoiceItemRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.repository.PaymentRepository;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F14 Giai đoạn D/E — pure Mockito, no Docker. Covers every {@code alt}/D-decision branch
 * {@link InvoiceServiceImpl} owns per {@code F14_FINANCE_INVOICE_CHECKLIST.md} §3 cụm 1/2, §4 (state
 * diagram) and D3-D6: msg#3/#16/#31 workspace guard, msg#7-8 family gather (D6), msg#19-20 pre-check,
 * msg#22 (D4 always SENT, never DRAFT), msg#26-27 (D5 clamp write-back; since QA R1 VQ-01 totalDue = subtotal minus
 * the deposit ACTUALLY deducted, request capped at the subtotal, same formula in the preview — replacing C's
 * "totalDue = subtotal always"), the fast pre-check + advisory-lock shape of {@code voidInvoice} (§4). D3 was chốt lại at Giai
 * đoạn E (2026-09-01): voidInvoice now BLOCKS an already-PAID invoice (product decision, not the diagram's
 * own default) — checked at both the fast pre-check and the post-lock re-check. D8 rule×path finding #4
 * was chốt lại the same pass: createInvoiceRecord now rejects taskIds outside the request clientId's family.
 * The real advisory lock and the claim-count race itself can't be exercised here — Mockito has no Postgres
 * — see the Testcontainers-based race/void integration tests for those.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InvoiceServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String PROFILE_ID = "profile-1";
    /** OC F1 (BG6): brand của đúng profile hoá đơn — test email kiểm nơi gọi truyền đúng giá trị này. */
    private static final xyz.hustlytasker.billing.service.AgencyBrand BRAND =
            new xyz.hustlytasker.billing.service.AgencyBrand("Studio Một", null, null, true, true);

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private FinanceProfileResolver financeProfileResolver;
    @Mock private ClientRepository clientRepository;
    @Mock private ClientBillingService clientBillingService;
    @Mock private TaskRepository taskRepository;
    @Mock private InvoiceRepository invoiceRepository;
    @Mock private InvoiceItemRepository invoiceItemRepository;
    @Mock private BillingProfileRepository billingProfileRepository;
    @Mock private EmailService emailService;
    @Mock private EntityManager entityManager;
    @Mock private xyz.hustlytasker.billing.service.AgencyBrandService agencyBrandService;
    // QA R1 review: voidInvoice reads the payments recorded against the invoice (mock default null = none).
    @Mock private PaymentRepository paymentRepository;
    // Payroll period round B: the workspace's periods (mock default: no period resolves).
    @Mock private PayrollPeriodQuery payrollPeriodQuery;

    private InvoiceServiceImpl service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-09-01T10:00:00Z"), ZoneId.systemDefault());
        service = new InvoiceServiceImpl(workspaceAccessService, financeProfileResolver, clientRepository,
                clientBillingService, taskRepository, invoiceRepository, invoiceItemRepository,
                billingProfileRepository, emailService, new ObjectMapper(), clock, entityManager,
                // F17 E: gate gói/quota — mock no-op
                org.mockito.Mockito.mock(xyz.hustlytasker.billing.service.EntitlementsService.class), org.mockito.Mockito.mock(xyz.hustlytasker.billing.service.QuotaService.class),
                // OC F1 (BG6): thương hiệu thư gửi khách — mock trả null được thay bằng giá trị thật ở test email
                agencyBrandService, paymentRepository, payrollPeriodQuery, org.mockito.Mockito.mock(xyz.hustlytasker.task.scope.ViewScopeResolver.class));

        when(financeProfileResolver.resolveProfileId(WORKSPACE_ID)).thenReturn(PROFILE_ID);
        when(agencyBrandService.forProfile(PROFILE_ID)).thenReturn(BRAND);
        // Final review 2026-10-19: create checks the client is one of this agency's (1207) — client 1 is, by default.
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(Client.builder().id(1).name("C")
                .status("ACTIVE").profileId(PROFILE_ID).depositBalance(BigDecimal.ZERO).build()));
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> {
            Invoice i = inv.getArgument(0);
            if (i.getId() == null) i.setId("inv-1");
            return i;
        });
    }

    private Task task(String id, Integer clientId, BigDecimal jobPriceUSD) {
        return Task.builder().id(id).title("Task " + id).workspaceId(WORKSPACE_ID).clientId(clientId)
                .status("Đang thực hiện").jobPriceUSD(jobPriceUSD).isArchived(false)
                .version(0).invoiceStatus(InvoiceTaskStatus.UNBILLED).build();
    }

    // ---- getUnbilledTasks -------------------------------------------------------------------------

    // msg#3-4 — workspace guard fails -> nothing else touched.
    @Test
    void getUnbilledTasks_notAdmin_throwsAndTouchesNothingElse() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        AppException ex = assertThrows(AppException.class,
                () -> service.getUnbilledTasks(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
        verifyNoInteractions(clientRepository, taskRepository);
    }

    // msg#7 — family gather empty (e.g. clientId doesn't resolve under this profile) -> empty list,
    // no IN () sent to the task query (documented guard against an invalid empty-IN on some providers).
    @Test
    void getUnbilledTasks_emptyClientFamily_returnsEmptyWithoutQueryingTasks() {
        when(clientRepository.findPortalScope(1, PROFILE_ID)).thenReturn(List.of());

        List<UnbilledTaskResponse> result = service.getUnbilledTasks(ADMIN_ID, WORKSPACE_ID, 1);

        assertTrue(result.isEmpty());
        verifyNoInteractions(taskRepository);
    }

    // msg#7-8 — D6: family gather includes root + sub-client, task query scoped to the whole family.
    @Test
    void getUnbilledTasks_familyGather_scopesTaskQueryToWholeFamily() {
        Client root = Client.builder().id(1).name("Root").status("ACTIVE").profileId(PROFILE_ID).build();
        Client subBrand = Client.builder().id(2).name("Sub-brand").status("ACTIVE").profileId(PROFILE_ID)
                .parentId(1).build();
        when(clientRepository.findPortalScope(1, PROFILE_ID)).thenReturn(List.of(root, subBrand));
        when(taskRepository.findUnbilledTasksByWorkspaceIdAndClientIdIn(WORKSPACE_ID, List.of(1, 2)))
                .thenReturn(List.of(task("t1", 2, BigDecimal.valueOf(100))));

        List<UnbilledTaskResponse> result = service.getUnbilledTasks(ADMIN_ID, WORKSPACE_ID, 1);

        assertEquals(1, result.size());
        assertEquals(2, result.get(0).getClientId(), "sub-brand's own task must surface under the family gather");
        verify(taskRepository).findUnbilledTasksByWorkspaceIdAndClientIdIn(WORKSPACE_ID, List.of(1, 2));
    }

    // ---- calculateInvoicePreview -------------------------------------------------------------------

    // D8 — preview must match what createInvoiceRecord will commit. QA R1 VQ-01 replaced the old pin
    // "totalDue = subtotal, no clamp applied": the preview now applies the SAME clamp create applies, against the
    // current balance — min(requested 500, balance 50, subtotal 300) = 50 -> total due 250 — without touching
    // ClientBillingService (no lock, no write).
    @Test
    void calculateInvoicePreview_appliesCreateClampWithCurrentBalance_totalDueNetOfExpectedDeposit() {
        when(taskRepository.countByIdInAndInvoiceStatus(List.of("t1"), InvoiceTaskStatus.INVOICED)).thenReturn(0L);
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID)).thenReturn(List.of(task("t1", 1, BigDecimal.valueOf(300))));
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(
                Client.builder().id(1).name("C").status("ACTIVE").depositBalance(BigDecimal.valueOf(50)).build()));

        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1"))
                .billingProfileId("bp-1").requestedDepositDeduction(BigDecimal.valueOf(500)).build();

        InvoicePreviewResponse preview = service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req);

        assertEquals(0, BigDecimal.valueOf(50).compareTo(preview.getExpectedDepositDeduction()),
                "expected deduction = min(requested, current balance, subtotal)");
        assertEquals(0, BigDecimal.valueOf(250).compareTo(preview.getTotalDue()),
                "totalDue = subtotal - expected deduction, the figure create will save");
        assertEquals(0, BigDecimal.valueOf(300).compareTo(preview.getSubtotalAmount()));
        assertEquals(0, BigDecimal.valueOf(500).compareTo(preview.getRequestedDepositDeduction()));
        assertEquals(0, BigDecimal.valueOf(50).compareTo(preview.getCurrentDepositBalance()));
        verifyNoInteractions(clientBillingService, invoiceRepository, invoiceItemRepository);
    }

    // QA R1 VQ-01 — a request above the subtotal is capped at the subtotal: the preview never shows more deposit used
    // than the invoice is worth, and never a negative total.
    @Test
    void calculateInvoicePreview_requestAboveSubtotal_cappedAtSubtotal_totalDueZero() {
        when(taskRepository.countByIdInAndInvoiceStatus(List.of("t1"), InvoiceTaskStatus.INVOICED)).thenReturn(0L);
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID)).thenReturn(List.of(task("t1", 1, BigDecimal.valueOf(300))));
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(
                Client.builder().id(1).name("C").status("ACTIVE").depositBalance(BigDecimal.valueOf(1000)).build()));

        InvoicePreviewResponse preview = service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID,
                CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1")).billingProfileId("bp-1")
                        .requestedDepositDeduction(BigDecimal.valueOf(500)).build());

        assertEquals(0, BigDecimal.valueOf(300).compareTo(preview.getExpectedDepositDeduction()));
        assertEquals(0, BigDecimal.ZERO.compareTo(preview.getTotalDue()));
    }

    // msg#19-20 via calculateInvoicePreview — already-invoiced tasks reject before any computation.
    @Test
    void calculateInvoicePreview_taskAlreadyInvoiced_throws() {
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID)).thenReturn(List.of(task("t1", 1, BigDecimal.TEN)));
        when(taskRepository.countByIdInAndInvoiceStatus(List.of("t1"), InvoiceTaskStatus.INVOICED)).thenReturn(1L);

        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1"))
                .billingProfileId("bp-1").requestedDepositDeduction(BigDecimal.ZERO).build();

        AppException ex = assertThrows(AppException.class,
                () -> service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req));
        assertEquals(ErrorCode.FINANCE_TASK_ALREADY_INVOICED, ex.getErrorCode());
    }

    // client missing from calculateInvoicePreview's own lookup -> current balance defaults to ZERO, not NPE.
    @Test
    void calculateInvoicePreview_clientMissing_defaultsBalanceToZero() {
        when(taskRepository.countByIdInAndInvoiceStatus(List.of("t1"), InvoiceTaskStatus.INVOICED)).thenReturn(0L);
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID)).thenReturn(List.of(task("t1", 1, BigDecimal.TEN)));
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.empty());

        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1"))
                .billingProfileId("bp-1").requestedDepositDeduction(BigDecimal.ZERO).build();

        InvoicePreviewResponse preview = service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req);
        assertEquals(0, BigDecimal.ZERO.compareTo(preview.getCurrentDepositBalance()));
    }

    // Giai đoạn D finding — a client belonging to a DIFFERENT profile/workspace must never leak its
    // depositBalance just because an admin of THIS workspace guessed its (small, sequential) integer id.
    // Regression pin for the cross-tenant IDOR fixed alongside the rule × path table (§ below).
    @Test
    void calculateInvoicePreview_clientBelongsToDifferentProfile_neverLeaksBalance() {
        when(taskRepository.countByIdInAndInvoiceStatus(List.of("t1"), InvoiceTaskStatus.INVOICED)).thenReturn(0L);
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID)).thenReturn(List.of(task("t1", 1, BigDecimal.TEN)));
        // findByIdAndProfileId correctly returns empty for a client id that exists but under a different
        // profile — the fix is calling THIS method (scoped), not the unscoped findById the bug used.
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.empty());

        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1"))
                .billingProfileId("bp-1").requestedDepositDeduction(BigDecimal.ZERO).build();

        InvoicePreviewResponse preview = service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req);

        assertEquals(0, BigDecimal.ZERO.compareTo(preview.getCurrentDepositBalance()));
        verify(clientRepository, never()).findById(anyInt());
    }

    // Audit 2026-09-12 (Medium): preview từng load task bằng findAllById trần — admin của BẤT KỲ workspace nào (kể
    // cả workspace tự tạo) đọc được tiêu đề + giá task của tenant khác chỉ bằng taskId. Nay task phải thuộc workspace
    // của đường dẫn, thiếu một id là 404 chung như id không tồn tại; và kiểm TRƯỚC câu đếm "đã lập hoá đơn" (không
    // lọc workspace) để câu đó không thành oracle xuyên tenant.
    @Test
    void calculateInvoicePreview_taskFromAnotherWorkspace_isNotFoundAndNothingLeaks() {
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1", "foreign"), WORKSPACE_ID))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN)));
        when(taskRepository.findAllById(List.of("t1", "foreign")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("foreign", 9, BigDecimal.valueOf(999))));

        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1", "foreign"))
                .billingProfileId("bp-1").requestedDepositDeduction(BigDecimal.ZERO).build();

        AppException ex = assertThrows(AppException.class,
                () -> service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req));
        assertEquals(ErrorCode.TASK_NOT_FOUND, ex.getErrorCode());
        verify(taskRepository, never()).countByIdInAndInvoiceStatus(anyCollection(), any());
    }

    // ---- createInvoiceRecord ------------------------------------------------------------------------

    private CreateInvoiceRequest.CreateInvoiceRequestBuilder baseCreateRequest() {
        return CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1", "t2"))
                .billingProfileId("bp-1").requestedDepositDeduction(BigDecimal.valueOf(50));
    }

    private BillingProfile billingProfile() {
        return BillingProfile.builder().id("bp-1").profileName("Default").beneficiaryName("ABC")
                .bankName("Bank").accountNumber("123").address("Addr").currency("USD").profileId(PROFILE_ID)
                .build();
    }

    // D8 rule×path finding #4 (chốt lại Giai đoạn E): createInvoiceRecord now cross-checks taskIds against
    // clientId's family (D6) the same way getUnbilledTasks already did — every happy-path test below needs
    // the family to actually contain clientId 1, or the new guard rejects them before reaching what they mean
    // to test.
    private void givenClientOneIsInItsOwnFamily() {
        when(clientRepository.findPortalScope(1, PROFILE_ID)).thenReturn(
                List.of(Client.builder().id(1).name("C").status("ACTIVE").profileId(PROFILE_ID).build()));
    }

    @Test
    void createInvoiceRecord_notAdmin_throwsAndTouchesNothingElse() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build()));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
        verifyNoInteractions(taskRepository, invoiceRepository, billingProfileRepository, clientBillingService);
    }

    // msg#19-20 — pre-check fails BEFORE the billing profile is even loaded.
    @Test
    void createInvoiceRecord_taskAlreadyInvoiced_throwsBeforeLoadingBillingProfile() {
        when(taskRepository.countByIdInAndInvoiceStatus(List.of("t1", "t2"), InvoiceTaskStatus.INVOICED))
                .thenReturn(1L);

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build()));
        assertEquals(ErrorCode.FINANCE_TASK_ALREADY_INVOICED, ex.getErrorCode());
        verifyNoInteractions(billingProfileRepository, invoiceRepository, clientBillingService);
    }

    @Test
    void createInvoiceRecord_billingProfileNotFound_throws() {
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build()));
        assertEquals(ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND, ex.getErrorCode());
        verifyNoInteractions(invoiceRepository, clientBillingService);
    }

    // msg#23-25 — claim doesn't cover the whole taskIds set (a concurrent invoice won part of it).
    @Test
    void createInvoiceRecord_claimIncomplete_throwsConcurrentInvoice() {
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("t2", 1, BigDecimal.TEN)));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(1); // only 1 of 2 claimed

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build()));
        assertEquals(ErrorCode.FINANCE_CONCURRENT_INVOICE, ex.getErrorCode());
        // Lost the race after the Invoice row itself was already saved once (msg#22 happens before msg#23) —
        // but the deposit clamp and item rows must never be reached.
        verifyNoInteractions(clientBillingService, invoiceItemRepository);
    }

    // Giai đoạn D rule×path finding #4, chốt lại Giai đoạn E: a task whose clientId falls outside the
    // request's clientId family (root + sub-client, D6) must be rejected before any claim/clamp/save is
    // attempted — previously an admin (or a buggy UI) could bill Client X's tasks onto Client Y's invoice.
    @Test
    void createInvoiceRecord_taskOutsideClientFamily_throwsAndTouchesNothingElse() {
        // Family for clientId 1 is just itself (no sub-clients) — t2 belongs to client 2, which is outside it.
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("t2", 2, BigDecimal.TEN)));

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build()));
        assertEquals(ErrorCode.FINANCE_TASK_CLIENT_MISMATCH, ex.getErrorCode());
        verifyNoInteractions(invoiceItemRepository, clientBillingService);
        verify(invoiceRepository, never()).save(any());
    }

    // msg#22/D4 — status is always SENT (never left to the column's own DRAFT default). QA R1 VQ-01 replaced C's old
    // pin "totalDue = subtotalAmount always": totalDue is now subtotal minus the deposit ACTUALLY deducted (300 - 50).
    @Test
    void createInvoiceRecord_happyPath_statusSentAndTotalDueIsSubtotalMinusActualDeposit() {
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.valueOf(100)), task("t2", 1, BigDecimal.valueOf(200))));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(2);
        when(clientBillingService.deductForInvoice(1, BigDecimal.valueOf(50))).thenReturn(BigDecimal.valueOf(50));

        InvoiceResponse response = service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID,
                baseCreateRequest().clientEmail(null).build());

        assertEquals("SENT", response.getStatus());
        assertEquals(0, BigDecimal.valueOf(250).compareTo(response.getTotalDue()));
        assertEquals(0, BigDecimal.valueOf(300).compareTo(response.getSubtotalAmount()));
        assertEquals(0, BigDecimal.valueOf(50).compareTo(response.getClientDepositDeducted()));
        assertEquals(0, BigDecimal.valueOf(50).compareTo(response.getDepositDeducted()));
        assertTrue(response.getInvoiceNumber().startsWith("INV-2026-"));
        verify(invoiceItemRepository).saveAll(argThat(items -> {
            var list = (List<?>) items;
            return list.size() == 2;
        }));
        verifyNoInteractions(emailService);
    }

    // msg#26-27 — deposit clamp: the ACTUAL deducted amount (possibly less than requested) is what gets
    // written to clientDepositDeducted, not the raw request. QA R1 VQ-01: subtotal raised from 20 to 200 so the
    // request (50) stays below it — with the old 20 the new cap-at-subtotal rule would (correctly) send 20, not 50 —
    // and totalDue must be net of the ACTUAL 12, not of the requested 50.
    @Test
    void createInvoiceRecord_depositClamp_writesActualDeductedNotRequested() {
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.valueOf(100)), task("t2", 1, BigDecimal.valueOf(100))));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(2);
        // requested 50, but the clamp inside ClientBillingService only had 12 available.
        when(clientBillingService.deductForInvoice(1, BigDecimal.valueOf(50))).thenReturn(BigDecimal.valueOf(12));

        InvoiceResponse response = service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build());

        assertEquals(0, BigDecimal.valueOf(12).compareTo(response.getClientDepositDeducted()),
                "clientDepositDeducted must be the actual clamped amount, not the raw requestedDepositDeduction");
        assertEquals(0, BigDecimal.valueOf(50).compareTo(response.getDepositDeducted()),
                "depositDeducted keeps the requested figure");
        assertEquals(0, BigDecimal.valueOf(188).compareTo(response.getTotalDue()),
                "totalDue = 200 - 12 actually deducted, never 200 - 50 requested");
    }

    // ---- QA R1 VQ-01: deposit formula, cap at subtotal, preview == create, email, void refund ----------------------

    private void givenCreatableInvoiceOf(BigDecimal... prices) {
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, prices[0]), task("t2", 1, prices[1])));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(2);
    }

    @Test
    void depositFormula_requestBelowBalance_takesTheRequest() {
        BigDecimal applied = InvoiceServiceImpl.expectedDepositDeduction(
                BigDecimal.valueOf(50), BigDecimal.valueOf(80), BigDecimal.valueOf(300));
        assertEquals(0, BigDecimal.valueOf(50).compareTo(applied));
        assertEquals(0, BigDecimal.valueOf(250).compareTo(InvoiceServiceImpl.totalDueAfterDeposit(BigDecimal.valueOf(300), applied)));
    }

    @Test
    void depositFormula_requestAboveBalance_clampedToBalance() {
        BigDecimal applied = InvoiceServiceImpl.expectedDepositDeduction(
                BigDecimal.valueOf(100), BigDecimal.valueOf(30), BigDecimal.valueOf(300));
        assertEquals(0, BigDecimal.valueOf(30).compareTo(applied));
        assertEquals(0, BigDecimal.valueOf(270).compareTo(InvoiceServiceImpl.totalDueAfterDeposit(BigDecimal.valueOf(300), applied)));
    }

    @Test
    void depositFormula_requestAboveSubtotal_cappedAtSubtotal_totalDueNeverNegative() {
        BigDecimal applied = InvoiceServiceImpl.expectedDepositDeduction(
                BigDecimal.valueOf(500), BigDecimal.valueOf(1000), BigDecimal.valueOf(300));
        assertEquals(0, BigDecimal.valueOf(300).compareTo(applied));
        assertEquals(0, BigDecimal.ZERO.compareTo(InvoiceServiceImpl.totalDueAfterDeposit(BigDecimal.valueOf(300), applied)));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                InvoiceServiceImpl.totalDueAfterDeposit(BigDecimal.valueOf(300), BigDecimal.valueOf(301))),
                "totalDue is floored at zero");
    }

    @Test
    void depositFormula_zeroOrNullRequest_orEmptyBalance_appliesNothing() {
        assertEquals(0, BigDecimal.ZERO.compareTo(InvoiceServiceImpl.expectedDepositDeduction(
                BigDecimal.ZERO, BigDecimal.valueOf(80), BigDecimal.valueOf(300))));
        assertEquals(0, BigDecimal.ZERO.compareTo(InvoiceServiceImpl.expectedDepositDeduction(
                null, BigDecimal.valueOf(80), BigDecimal.valueOf(300))));
        assertEquals(0, BigDecimal.ZERO.compareTo(InvoiceServiceImpl.expectedDepositDeduction(
                BigDecimal.valueOf(50), BigDecimal.ZERO, BigDecimal.valueOf(300))));
        assertEquals(0, BigDecimal.ZERO.compareTo(InvoiceServiceImpl.expectedDepositDeduction(
                BigDecimal.valueOf(50), BigDecimal.valueOf(-5), BigDecimal.valueOf(300))),
                "a (corrupt) negative balance never turns into a negative deduction");
        assertEquals(0, BigDecimal.valueOf(300).compareTo(
                InvoiceServiceImpl.totalDueAfterDeposit(BigDecimal.valueOf(300), BigDecimal.ZERO)));
    }

    // Request above the subtotal: create asks ClientBillingService for the SUBTOTAL, never for more — no deposit is taken
    // beyond what the invoice is worth — and the invoice is fully covered (total due 0). depositDeducted keeps the request.
    @Test
    void createInvoiceRecord_requestAboveSubtotal_deductsAtMostTheSubtotal() {
        givenCreatableInvoiceOf(BigDecimal.valueOf(100), BigDecimal.valueOf(200));
        when(clientBillingService.deductForInvoice(eq(1), any())).thenAnswer(inv -> inv.getArgument(1));

        InvoiceResponse response = service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID,
                baseCreateRequest().requestedDepositDeduction(BigDecimal.valueOf(500)).build());

        ArgumentCaptor<BigDecimal> requested = ArgumentCaptor.forClass(BigDecimal.class);
        verify(clientBillingService).deductForInvoice(eq(1), requested.capture());
        assertEquals(0, BigDecimal.valueOf(300).compareTo(requested.getValue()),
                "the request sent to the deposit clamp is capped at the subtotal");
        assertEquals(0, BigDecimal.valueOf(300).compareTo(response.getClientDepositDeducted()));
        assertEquals(0, BigDecimal.valueOf(500).compareTo(response.getDepositDeducted()));
        assertEquals(0, BigDecimal.ZERO.compareTo(response.getTotalDue()));
    }

    @Test
    void createInvoiceRecord_zeroDeposit_totalDueIsSubtotal() {
        givenCreatableInvoiceOf(BigDecimal.valueOf(100), BigDecimal.valueOf(200));
        when(clientBillingService.deductForInvoice(1, BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);

        InvoiceResponse response = service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID,
                baseCreateRequest().requestedDepositDeduction(BigDecimal.ZERO).build());

        assertEquals(0, BigDecimal.ZERO.compareTo(response.getClientDepositDeducted()));
        assertEquals(0, BigDecimal.valueOf(300).compareTo(response.getTotalDue()));
    }

    // The saved row (not just the response) carries the net total — portal list/detail and the PDF read Invoice.totalDue.
    @Test
    void createInvoiceRecord_savedInvoiceRowCarriesNetTotalDue() {
        givenCreatableInvoiceOf(BigDecimal.valueOf(100), BigDecimal.valueOf(200));
        when(clientBillingService.deductForInvoice(1, BigDecimal.valueOf(50))).thenReturn(BigDecimal.valueOf(50));

        service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build());

        ArgumentCaptor<Invoice> saved = ArgumentCaptor.forClass(Invoice.class);
        verify(invoiceRepository, atLeastOnce()).save(saved.capture());
        Invoice last = saved.getAllValues().get(saved.getAllValues().size() - 1);
        assertEquals(0, BigDecimal.valueOf(250).compareTo(last.getTotalDue()));
        assertEquals(0, BigDecimal.valueOf(50).compareTo(last.getClientDepositDeducted()));
        assertEquals(0, BigDecimal.valueOf(300).compareTo(last.getSubtotalAmount()));
    }

    // The invoice-created email states the amount the client owes: net of the deposit actually used.
    @Test
    void createInvoiceRecord_emailCarriesTotalDueNetOfActualDeposit() {
        givenCreatableInvoiceOf(BigDecimal.valueOf(100), BigDecimal.valueOf(200));
        when(clientBillingService.deductForInvoice(1, BigDecimal.valueOf(50))).thenReturn(BigDecimal.valueOf(50));

        service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().clientEmail("client@example.com").build());

        ArgumentCaptor<BigDecimal> amount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(emailService).sendInvoiceCreatedEmail(eq("client@example.com"), anyString(), amount.capture(),
                eq("USD"), eq(BRAND.toMailBrand()));
        assertEquals(0, BigDecimal.valueOf(250).compareTo(amount.getValue()));
    }

    // preview == create: the SAME request against the SAME balance gives the same deposit and the same total, with the
    // REAL ClientBillingServiceImpl clamp (only its repository is mocked) — one formula, not two that happen to agree.
    @Test
    void previewEqualsCreate_forEveryDepositShape() {
        record Shape(String name, BigDecimal requested, BigDecimal balance) { }
        List<Shape> shapes = List.of(
                new Shape("below balance", BigDecimal.valueOf(50), BigDecimal.valueOf(80)),
                new Shape("above balance", BigDecimal.valueOf(100), BigDecimal.valueOf(30)),
                new Shape("above subtotal", BigDecimal.valueOf(500), BigDecimal.valueOf(1000)),
                new Shape("zero request", BigDecimal.ZERO, BigDecimal.valueOf(80)),
                new Shape("empty balance", BigDecimal.valueOf(40), BigDecimal.ZERO));
        for (Shape shape : shapes) {
            ClientRepository clients = mock(ClientRepository.class);
            when(clients.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(
                    Client.builder().id(1).name("C").status("ACTIVE").depositBalance(shape.balance()).build()));
            when(clients.findPortalScope(1, PROFILE_ID)).thenReturn(
                    List.of(Client.builder().id(1).name("C").status("ACTIVE").profileId(PROFILE_ID).build()));
            when(clients.lockDepositBalanceForUpdate(1)).thenReturn(shape.balance());
            InvoiceServiceImpl realClamp = new InvoiceServiceImpl(workspaceAccessService, financeProfileResolver, clients,
                    new xyz.hustlytasker.client.service.impl.ClientBillingServiceImpl(clients), taskRepository,
                    invoiceRepository, invoiceItemRepository, billingProfileRepository, emailService, new ObjectMapper(),
                    Clock.fixed(Instant.parse("2026-09-01T10:00:00Z"), ZoneId.systemDefault()), entityManager,
                    mock(xyz.hustlytasker.billing.service.EntitlementsService.class),
                    mock(xyz.hustlytasker.billing.service.QuotaService.class), agencyBrandService, paymentRepository,
                    payrollPeriodQuery, org.mockito.Mockito.mock(xyz.hustlytasker.task.scope.ViewScopeResolver.class));
            when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
            when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1", "t2"), WORKSPACE_ID))
                    .thenReturn(List.of(task("t1", 1, BigDecimal.valueOf(100)), task("t2", 1, BigDecimal.valueOf(200))));
            when(taskRepository.findAllById(List.of("t1", "t2")))
                    .thenReturn(List.of(task("t1", 1, BigDecimal.valueOf(100)), task("t2", 1, BigDecimal.valueOf(200))));
            when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
            when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                    .thenReturn(2);
            CreateInvoiceRequest req = baseCreateRequest().requestedDepositDeduction(shape.requested()).build();

            InvoicePreviewResponse preview = realClamp.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req);
            InvoiceResponse created = realClamp.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, req);

            assertEquals(0, preview.getExpectedDepositDeduction().compareTo(created.getClientDepositDeducted()),
                    shape.name() + ": preview deposit must equal the deposit create deducts");
            assertEquals(0, preview.getTotalDue().compareTo(created.getTotalDue()),
                    shape.name() + ": preview total must equal the total create saves");
            assertEquals(0, created.getSubtotalAmount().subtract(created.getClientDepositDeducted())
                    .compareTo(created.getTotalDue()), shape.name() + ": subtotal - deposit line = total due");
            if (created.getClientDepositDeducted().signum() > 0) {
                verify(clients).decrementDepositBalance(1, created.getClientDepositDeducted());
            } else {
                verify(clients, never()).decrementDepositBalance(anyInt(), any());
            }
        }
    }

    // msg#29 — email is best-effort, only sent when an address was actually supplied.
    @Test
    void createInvoiceRecord_clientEmailBlank_doesNotSendEmail() {
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("t2", 1, BigDecimal.TEN)));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(2);
        when(clientBillingService.deductForInvoice(anyInt(), any())).thenReturn(BigDecimal.ZERO);

        service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().clientEmail("   ").build());

        verifyNoInteractions(emailService);
    }

    @Test
    void createInvoiceRecord_clientEmailPresent_sendsInvoiceCreatedEmail() {
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("t2", 1, BigDecimal.TEN)));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(2);
        when(clientBillingService.deductForInvoice(anyInt(), any())).thenReturn(BigDecimal.ZERO);

        service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID,
                baseCreateRequest().clientEmail("client@example.com").build());

        verify(emailService).sendInvoiceCreatedEmail(eq("client@example.com"), anyString(),
                eq(BigDecimal.valueOf(20)), eq("USD"), eq(BRAND.toMailBrand()));
    }

    // ---- getClientInvoices ---------------------------------------------------------------------------

    @Test
    void getClientInvoices_delegatesAfterGuard() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                // AF A3 allowlist (Q-AF-7 = (b)): danh sách hoá đơn là đường lấy dữ liệu về khi LOCKED — guard đổi sang IgnoringLock.
                .when(workspaceAccessService).verifyAccessIgnoringLock(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () -> service.getClientInvoices(ADMIN_ID, WORKSPACE_ID, 1));
        verifyNoInteractions(invoiceRepository);
    }

    // ---- voidInvoice -----------------------------------------------------------------------------

    private Invoice invoice(String id, InvoiceStatus status, BigDecimal clientDepositDeducted) {
        return Invoice.builder().id(id).invoiceNumber("INV-2026-AAAAAAAA").clientId(1).workspaceId(WORKSPACE_ID)
                .createdBy(ADMIN_ID).issueDate(java.time.LocalDateTime.now()).subtotalAmount(BigDecimal.TEN)
                .depositDeducted(BigDecimal.ZERO).taxPercent(BigDecimal.ZERO).taxAmount(BigDecimal.ZERO)
                .totalDue(BigDecimal.TEN).status(status).billingSnapshot("{}")
                .clientDepositDeducted(clientDepositDeducted).build();
    }

    @Test
    void voidInvoice_notAdmin_throwsBeforeAnyRepositoryCall() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () -> service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1"));
        verifyNoInteractions(invoiceRepository, taskRepository, clientBillingService);
    }

    // Fast pre-check catches an already-void invoice BEFORE the advisory lock is even acquired.
    @Test
    void voidInvoice_alreadyVoidFastPreCheck_throwsBeforeAcquiringLock() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.VOID, null)));

        AppException ex = assertThrows(AppException.class,
                () -> service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1"));
        assertEquals(ErrorCode.FINANCE_INVOICE_ALREADY_VOID, ex.getErrorCode());
        verify(invoiceRepository, never()).acquireAdvisoryLock(anyString());
    }

    // Double-void race: passes the fast pre-check (not void yet), but a concurrent void already flipped
    // it to VOID by the time this thread re-reads under the lock -> second re-check catches it.
    @Test
    void voidInvoice_raceLostOnPostLockRecheck_throwsAlreadyVoid() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.SENT, BigDecimal.TEN))) // fast pre-check
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.VOID, BigDecimal.TEN))); // post-lock re-read

        AppException ex = assertThrows(AppException.class,
                () -> service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1"));
        assertEquals(ErrorCode.FINANCE_INVOICE_ALREADY_VOID, ex.getErrorCode());
        verify(invoiceRepository).acquireAdvisoryLock("finance:invoice:inv-1");
        verifyNoInteractions(taskRepository, clientBillingService);
    }

    // D3 (chốt lại Giai đoạn E, 2026-09-01): voidInvoice BLOCKS an already-PAID invoice — a deliberate
    // product decision, not the state diagram's own default. Fast pre-check catches it before the
    // advisory lock is even acquired, same shape as the already-void fast pre-check above.
    @Test
    void voidInvoice_alreadyPaidFastPreCheck_throwsBeforeAcquiringLock() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.PAID, BigDecimal.valueOf(30))));

        AppException ex = assertThrows(AppException.class,
                () -> service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1"));
        assertEquals(ErrorCode.FINANCE_INVOICE_ALREADY_PAID, ex.getErrorCode());
        verify(invoiceRepository, never()).acquireAdvisoryLock(anyString());
        verifyNoInteractions(taskRepository, clientBillingService);
    }

    // Race variant: passes the fast pre-check (still SENT), but recordPayment's flip to PAID (made under this same
    // lock since QA R1 VQ-02) lands between the fast pre-check and this thread acquiring the advisory lock -> the
    // post-lock re-check must catch it too, not just the fast pre-check.
    @Test
    void voidInvoice_flippedToPaidBetweenFastCheckAndLock_throwsOnPostLockRecheck() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.SENT, BigDecimal.TEN))) // fast pre-check
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.PAID, BigDecimal.TEN))); // post-lock re-read

        AppException ex = assertThrows(AppException.class,
                () -> service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1"));
        assertEquals(ErrorCode.FINANCE_INVOICE_ALREADY_PAID, ex.getErrorCode());
        verify(invoiceRepository).acquireAdvisoryLock("finance:invoice:inv-1");
        verifyNoInteractions(taskRepository, clientBillingService);
    }

    // D5 — clientDepositDeducted is nullable; the void path must not NPE, passes null straight through
    // to ClientBillingService.refund, which itself treats null as a no-op (verified in its own test).
    @Test
    void voidInvoice_nullClientDepositDeducted_doesNotNpeAndDelegatesNullToRefund() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.SENT, null)));
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> inv.getArgument(0));

        assertDoesNotThrow(() -> service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1"));
        verify(clientBillingService).refund(1, null);
    }

    // Exact order: fast pre-check -> lock -> re-read/re-check -> task reversal -> refund -> save VOID.
    @Test
    void voidInvoice_ordersLockBeforeReReadBeforeSideEffects() {
        Invoice fastCheck = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.TEN);
        Invoice reRead = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.TEN);
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(fastCheck))
                .thenReturn(Optional.of(reRead));
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> inv.getArgument(0));

        service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1");

        InOrder inOrder = inOrder(invoiceRepository, entityManager, taskRepository, clientBillingService);
        inOrder.verify(invoiceRepository).findByIdAndWorkspaceId("inv-1", WORKSPACE_ID); // fast pre-check
        inOrder.verify(invoiceRepository).acquireAdvisoryLock("finance:invoice:inv-1");
        inOrder.verify(entityManager).clear(); // MUST happen before the re-read, or it returns the stale cached fastCheck instance
        inOrder.verify(invoiceRepository).findByIdAndWorkspaceId("inv-1", WORKSPACE_ID); // re-read under lock
        inOrder.verify(taskRepository).reverseInvoicedTasksForInvoice("inv-1", WORKSPACE_ID);
        inOrder.verify(clientBillingService).refund(1, BigDecimal.TEN);
        inOrder.verify(invoiceRepository).save(argThat(i -> i.getStatus() == InvoiceStatus.VOID));
    }

    // QA R1 VQ-01 — void refunds exactly the deposit ACTUALLY deducted (clientDepositDeducted 30), never the requested
    // figure (depositDeducted 80): refunding the request would mint deposit the client never had.
    @Test
    void voidInvoice_refundsActualDeductedNotRequested() {
        Invoice inv = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.valueOf(30));
        inv.setDepositDeducted(BigDecimal.valueOf(80));
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID)).thenReturn(Optional.of(inv));
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(a -> a.getArgument(0));

        service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1");

        verify(clientBillingService).refund(1, BigDecimal.valueOf(30));
        verify(clientBillingService, never()).refund(anyInt(), eq(BigDecimal.valueOf(80)));
    }

    // Regression pin for the real Hibernate-identity-map bug FinanceVoidInvoiceRaceIntegrationTest caught
    // (Giai đoạn D, real Postgres): without entityManager.clear() between the advisory lock and the
    // re-read, Hibernate's first-level cache returns the SAME stale managed Invoice instance from the fast
    // pre-check instead of a fresh row — so a concurrent void that committed VOID while this thread waited
    // for the lock would never be seen, and every racer would succeed instead of exactly one.
    @Test
    void voidInvoice_clearsPersistenceContextAfterLockBeforeReRead() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.SENT, BigDecimal.TEN)));
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> inv.getArgument(0));

        service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1");

        verify(entityManager).clear();
    }

    // ---- QA R1 review (2026-10-09): void vs payments, legacy rows, amount owed -----------------------------------------

    // Since VQ-02 a part-paid invoice stays SENT, so D3's PAID check alone let it be voided: deposit refunded, tasks back
    // to UNBILLED, the 400 payment left pointing at a VOID invoice. The sum is read UNDER the lock recordPayment holds.
    @Test
    void voidInvoice_partPaidInvoice_refusedUnderLock_nothingReversedOrRefunded() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.SENT, BigDecimal.TEN)));
        when(paymentRepository.sumAmountByWorkspaceIdAndInvoiceId(WORKSPACE_ID, "inv-1"))
                .thenReturn(BigDecimal.valueOf(400));

        AppException ex = assertThrows(AppException.class,
                () -> service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1"));

        assertEquals(ErrorCode.FINANCE_INVOICE_ALREADY_PAID, ex.getErrorCode());
        InOrder inOrder = inOrder(invoiceRepository, paymentRepository);
        inOrder.verify(invoiceRepository).acquireAdvisoryLock("finance:invoice:inv-1");
        inOrder.verify(paymentRepository).sumAmountByWorkspaceIdAndInvoiceId(WORKSPACE_ID, "inv-1");
        verifyNoInteractions(taskRepository, clientBillingService);
        verify(invoiceRepository, never()).save(any(Invoice.class));
    }

    @Test
    void voidInvoice_noPaymentRecorded_sumZero_voidsAndRefunds() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.SENT, BigDecimal.TEN)));
        when(paymentRepository.sumAmountByWorkspaceIdAndInvoiceId(WORKSPACE_ID, "inv-1")).thenReturn(BigDecimal.ZERO);
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(a -> a.getArgument(0));

        InvoiceResponse voided = service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1");

        assertEquals("VOID", voided.getStatus());
        verify(taskRepository).reverseInvoicedTasksForInvoice("inv-1", WORKSPACE_ID);
        verify(clientBillingService).refund(1, BigDecimal.TEN);
    }

    // Legacy row left by the old VQ-02 bug: voided once (tasks released, deposit refunded), then flipped to PAID by a
    // payment; deleting that payment used to reopen it. A second void must put it back to VOID WITHOUT refunding again.
    @Test
    void voidInvoice_tasksAlreadyReleasedByAnEarlierVoid_setsVoidWithoutASecondRefund() {
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID))
                .thenReturn(Optional.of(invoice("inv-1", InvoiceStatus.SENT, BigDecimal.valueOf(40))));
        when(invoiceRepository.tasksReleasedByEarlierVoid("inv-1")).thenReturn(true);
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(a -> a.getArgument(0));

        InvoiceResponse voided = service.voidInvoice(ADMIN_ID, WORKSPACE_ID, "inv-1");

        assertEquals("VOID", voided.getStatus());
        verify(clientBillingService, never()).refund(anyInt(), any());
        InOrder inOrder = inOrder(invoiceRepository, taskRepository);
        inOrder.verify(invoiceRepository).tasksReleasedByEarlierVoid("inv-1"); // read BEFORE the reversal empties it
        inOrder.verify(taskRepository).reverseInvoicedTasksForInvoice("inv-1", WORKSPACE_ID);
    }

    private static Invoice figures(String subtotal, String tax, String totalDue, String clientDeducted) {
        return Invoice.builder().id("inv-x").subtotalAmount(new BigDecimal(subtotal)).taxAmount(new BigDecimal(tax))
                .totalDue(new BigDecimal(totalDue))
                .clientDepositDeducted(clientDeducted == null ? null : new BigDecimal(clientDeducted)).build();
    }

    @Test
    void amountOwed_newRow_isTheSavedTotalDue() {
        assertEquals(0, new BigDecimal("250").compareTo(InvoiceServiceImpl.amountOwed(figures("300", "0", "250", "50"))));
        assertEquals(0, BigDecimal.ZERO.compareTo(InvoiceServiceImpl.amountOwed(figures("120", "0", "0", "120"))));
        assertEquals(0, new BigDecimal("60").compareTo(InvoiceServiceImpl.amountOwed(figures("60", "0", "60", "0"))));
    }

    // Issued before VQ-01: totalDue = subtotal although 50 of deposit was taken -> the client owes 250, not 300.
    @Test
    void amountOwed_preVq01Row_isTheSubtotalNetOfTheDepositActuallyTaken() {
        assertEquals(0, new BigDecimal("250").compareTo(InvoiceServiceImpl.amountOwed(figures("300", "0", "300", "50"))));
    }

    // Legacy app rows: totalDue = subtotal + tax - requested deduction (prepaid included) is never above the net figure,
    // so the stored total is kept; a null clientDepositDeducted (pre-column rows) changes nothing.
    @Test
    void amountOwed_legacyAppRows_keepTheStoredTotal() {
        assertEquals(0, new BigDecimal("80").compareTo(InvoiceServiceImpl.amountOwed(figures("100", "10", "80", "20"))));
        assertEquals(0, new BigDecimal("300").compareTo(InvoiceServiceImpl.amountOwed(figures("300", "0", "300", null))));
    }

    // ---- QA R3 VQ-06: a cancelled or archived task is never billed -----------------------------------------------------

    @Test
    void vq06_preview_refusesWhenAnySelectedTaskIsNotBillable() {
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN)));
        when(taskRepository.countNotBillableByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID)).thenReturn(1L);

        AppException ex = assertThrows(AppException.class, () -> service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID,
                CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1")).billingProfileId("bp-1")
                        .requestedDepositDeduction(BigDecimal.ZERO).build()));

        assertEquals(ErrorCode.FINANCE_TASK_NOT_BILLABLE, ex.getErrorCode());
        assertEquals(1602, ErrorCode.FINANCE_TASK_NOT_BILLABLE.getCode());
    }

    @Test
    void vq06_create_refusesBeforeAnythingIsLoadedOrWritten() {
        when(taskRepository.countNotBillableByIdInAndWorkspaceId(List.of("t1", "t2"), WORKSPACE_ID)).thenReturn(1L);

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build()));

        assertEquals(ErrorCode.FINANCE_TASK_NOT_BILLABLE, ex.getErrorCode());
        verifyNoInteractions(billingProfileRepository, invoiceRepository, clientBillingService, invoiceItemRepository);
        verify(taskRepository, never()).claimUnbilledTasksForInvoice(anyCollection(), anyString(), anyString());
    }

    /** Cancelled/archived between the pre-check and the claim: the claim's own predicate skips it, and it is named. */
    @Test
    void vq06_claimShortBecauseATaskStoppedBeingBillable_saysNotBillable_notConcurrent() {
        givenClientOneIsInItsOwnFamily();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("t2", 1, BigDecimal.TEN)));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(1);
        when(taskRepository.countNotBillableByIdInAndWorkspaceId(List.of("t1", "t2"), WORKSPACE_ID))
                .thenReturn(0L, 1L); // billable at the pre-check, not any more after the claim

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build()));

        assertEquals(ErrorCode.FINANCE_TASK_NOT_BILLABLE, ex.getErrorCode());
        verifyNoInteractions(clientBillingService, invoiceItemRepository);
    }

    // ---- QA R3 VQ-07: the issuer is frozen in the snapshot at issue -----------------------------------------------------

    @Test
    void vq07_create_freezesTheIssuingAgencyInTheBillingSnapshot() throws Exception {
        givenClientOneIsInItsOwnFamily();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("t2", 1, BigDecimal.TEN)));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(2);

        service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build());

        ArgumentCaptor<Invoice> saved = ArgumentCaptor.forClass(Invoice.class);
        verify(invoiceRepository, atLeastOnce()).save(saved.capture());
        tools.jackson.databind.JsonNode snapshot = new ObjectMapper().readTree(saved.getValue().getBillingSnapshot());
        assertEquals("Studio Một", snapshot.get("issuerName").asString());
        assertEquals("ABC", snapshot.get("beneficiaryName").asString());
        assertEquals("123", snapshot.get("accountNumber").asString());
    }

    // Task prices have no scale limit but payments are entered in cents: owed is rounded to cents (HALF_UP).
    @Test
    void amountOwed_isRoundedToCents() {
        assertEquals(new BigDecimal("33.33"), InvoiceServiceImpl.amountOwed(figures("33.334", "0", "33.334", "0")));
        assertEquals(new BigDecimal("33.34"), InvoiceServiceImpl.amountOwed(figures("33.335", "0", "33.335", "0")));
    }

    // ---- Final review 2026-10-19: a client of another agency ---------------------------------------------------------

    /**
     * An invoice of free lines selects no task, so the task family check never ran: create must still refuse a client that is
     * not this agency's (1207) before anything is written — no row, no claim, no deposit taken from the other agency's client.
     */
    @Test
    void createInvoiceRecord_freeLinesForAClientOfAnotherAgency_1207_nothingWrittenNoDepositTaken() {
        when(clientRepository.findByIdAndProfileId(77, PROFILE_ID)).thenReturn(Optional.empty());
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(77).billingProfileId("bp-1")
                .requestedDepositDeduction(BigDecimal.valueOf(500))
                .items(List.of(CreateInvoiceRequest.LineItem.builder().description("Consulting").quantity(1)
                        .unitPrice(BigDecimal.valueOf(1000)).build()))
                .build();

        AppException ex = assertThrows(AppException.class, () -> service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, req));

        assertEquals(ErrorCode.FINANCE_CLIENT_NOT_FOUND, ex.getErrorCode());
        verifyNoInteractions(clientBillingService, invoiceItemRepository);
        verify(invoiceRepository, never()).save(any(Invoice.class));
    }

    /** The preview names the same problem as create (D8) and never shows the other agency's balance. */
    @Test
    void calculateInvoicePreview_clientOfAnotherAgency_isAClientIdIssue_balanceZero() {
        when(clientRepository.findByIdAndProfileId(77, PROFILE_ID)).thenReturn(Optional.empty());
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(77).billingProfileId("bp-1")
                .requestedDepositDeduction(BigDecimal.valueOf(500))
                .items(List.of(CreateInvoiceRequest.LineItem.builder().description("Consulting").quantity(1)
                        .unitPrice(BigDecimal.valueOf(1000)).build()))
                .build();

        InvoicePreviewResponse preview = service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req);

        assertEquals(List.of("clientId"), preview.getIssues().stream().map(InvoicePreviewResponse.Issue::getField).toList());
        assertEquals(1207, preview.getIssues().getFirst().getCode());
        assertEquals(0, BigDecimal.ZERO.compareTo(preview.getCurrentDepositBalance()));
        assertEquals(0, BigDecimal.ZERO.compareTo(preview.getExpectedDepositDeduction()));
        verifyNoInteractions(clientBillingService);
    }
}
