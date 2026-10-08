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
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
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
 * msg#22 (D4 always SENT, never DRAFT), msg#26-27 (D5 clamp write-back, C's "totalDue = subtotal always"
 * finding), the fast pre-check + advisory-lock shape of {@code voidInvoice} (§4). D3 was chốt lại at Giai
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
                agencyBrandService);

        when(financeProfileResolver.resolveProfileId(WORKSPACE_ID)).thenReturn(PROFILE_ID);
        when(agencyBrandService.forProfile(PROFILE_ID)).thenReturn(BRAND);
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> {
            Invoice i = inv.getArgument(0);
            if (i.getId() == null) i.setId("inv-1");
            return i;
        });
    }

    private Task task(String id, Integer clientId, BigDecimal jobPriceUSD) {
        return Task.builder().id(id).title("Task " + id).workspaceId(WORKSPACE_ID).clientId(clientId)
                .status("Đang thực hiện").jobPriceUSD(jobPriceUSD).isArchived(false).isPenalized(false)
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

    // D8 — preview must match what createInvoiceRecord will commit: totalDue = subtotal, no clamp applied.
    @Test
    void calculateInvoicePreview_totalDueIsSubtotal_noClampApplied() {
        when(taskRepository.countByIdInAndInvoiceStatus(List.of("t1"), InvoiceTaskStatus.INVOICED)).thenReturn(0L);
        when(taskRepository.findAllByIdInAndWorkspaceId(List.of("t1"), WORKSPACE_ID)).thenReturn(List.of(task("t1", 1, BigDecimal.valueOf(300))));
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(
                Client.builder().id(1).name("C").status("ACTIVE").depositBalance(BigDecimal.valueOf(50)).build()));

        CreateInvoiceRequest req = CreateInvoiceRequest.builder().clientId(1).taskIds(List.of("t1"))
                .billingProfileId("bp-1").requestedDepositDeduction(BigDecimal.valueOf(500)).build();

        InvoicePreviewResponse preview = service.calculateInvoicePreview(ADMIN_ID, WORKSPACE_ID, req);

        assertEquals(0, BigDecimal.valueOf(300).compareTo(preview.getTotalDue()),
                "totalDue must equal subtotal, never subtotal minus a clamp that hasn't happened yet");
        assertEquals(0, BigDecimal.valueOf(300).compareTo(preview.getSubtotalAmount()));
        assertEquals(0, BigDecimal.valueOf(50).compareTo(preview.getCurrentDepositBalance()));
        verifyNoInteractions(clientBillingService, invoiceRepository, invoiceItemRepository);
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

    // msg#22/D4 — status is always SENT (never left to the column's own DRAFT default). C's own finding —
    // totalDue = subtotalAmount always, msg#27 never rewrites it even though the deposit clamp changes.
    @Test
    void createInvoiceRecord_happyPath_statusSentAndTotalDueIsSubtotalNotNetOfDeposit() {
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
        assertEquals(0, BigDecimal.valueOf(300).compareTo(response.getTotalDue()));
        assertEquals(0, BigDecimal.valueOf(300).compareTo(response.getSubtotalAmount()));
        assertEquals(0, BigDecimal.valueOf(50).compareTo(response.getClientDepositDeducted()));
        assertTrue(response.getInvoiceNumber().startsWith("INV-2026-"));
        verify(invoiceItemRepository).saveAll(argThat(items -> {
            var list = (List<?>) items;
            return list.size() == 2;
        }));
        verifyNoInteractions(emailService);
    }

    // msg#26-27 — deposit clamp: the ACTUAL deducted amount (possibly less than requested) is what gets
    // written to clientDepositDeducted, not the raw request.
    @Test
    void createInvoiceRecord_depositClamp_writesActualDeductedNotRequested() {
        givenClientOneIsInItsOwnFamily();
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(billingProfile()));
        when(taskRepository.findAllById(List.of("t1", "t2")))
                .thenReturn(List.of(task("t1", 1, BigDecimal.TEN), task("t2", 1, BigDecimal.TEN)));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WORKSPACE_ID), anyString()))
                .thenReturn(2);
        // requested 50, but the clamp inside ClientBillingService only had 12 available.
        when(clientBillingService.deductForInvoice(1, BigDecimal.valueOf(50))).thenReturn(BigDecimal.valueOf(12));

        InvoiceResponse response = service.createInvoiceRecord(ADMIN_ID, WORKSPACE_ID, baseCreateRequest().build());

        assertEquals(0, BigDecimal.valueOf(12).compareTo(response.getClientDepositDeducted()),
                "clientDepositDeducted must be the actual clamped amount, not the raw requestedDepositDeduction");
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

    // Race variant: passes the fast pre-check (still SENT), but recordPayment's best-effort flip to PAID
    // (msg#52) lands between the fast pre-check and this thread acquiring the advisory lock -> the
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
}
