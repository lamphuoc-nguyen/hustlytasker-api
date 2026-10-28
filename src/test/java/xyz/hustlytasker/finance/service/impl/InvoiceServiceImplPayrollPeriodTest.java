package xyz.hustlytasker.finance.service.impl;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Payroll period round B (KE-HOACH-KY-LUONG §4.6, 1608) — the period rules of {@link InvoiceServiceImpl} with mocks: the
 * {@code periodId} filters, 1603 for a period outside the workspace, 1608 from the preview, create's pre-check AND the claim
 * (a claim that falls short because a task is outside the period is named 1608, nothing else is written), and the period
 * an invoice is stamped with (asked, shared by all its tasks, or none).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InvoiceServiceImplPayrollPeriodTest {

    private static final String WS = "ws-1";
    private static final String ADMIN = "admin-1";
    private static final String PROFILE = "profile-1";
    private static final PayrollPeriodQuery.PeriodState OCT =
            new PayrollPeriodQuery.PeriodState("p-oct", "October 2026", PayrollPeriodQuery.PeriodStatus.OPEN);
    private static final PayrollPeriodQuery.PeriodState SEP =
            new PayrollPeriodQuery.PeriodState("p-sep", "September 2026", PayrollPeriodQuery.PeriodStatus.CLOSED);

    @Mock private xyz.hustlytasker.tenant.service.WorkspaceAccessService workspaceAccessService;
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
    @Mock private PaymentRepository paymentRepository;
    @Mock private PayrollPeriodQuery payrollPeriodQuery;

    private InvoiceServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new InvoiceServiceImpl(workspaceAccessService, financeProfileResolver, clientRepository,
                clientBillingService, taskRepository, invoiceRepository, invoiceItemRepository, billingProfileRepository,
                emailService, new ObjectMapper(), Clock.fixed(Instant.parse("2026-10-13T10:00:00Z"), ZoneId.systemDefault()),
                entityManager, mock(xyz.hustlytasker.billing.service.EntitlementsService.class),
                mock(xyz.hustlytasker.billing.service.QuotaService.class), agencyBrandService, paymentRepository,
                payrollPeriodQuery, org.mockito.Mockito.mock(xyz.hustlytasker.task.scope.ViewScopeResolver.class));
        when(financeProfileResolver.resolveProfileId(WS)).thenReturn(PROFILE);
        when(clientRepository.findByIdAndProfileId(1, PROFILE)).thenReturn(Optional.of(
                Client.builder().id(1).name("C").status("ACTIVE").profileId(PROFILE).build()));
        when(clientRepository.findPortalScope(1, PROFILE)).thenReturn(
                List.of(Client.builder().id(1).name("C").status("ACTIVE").profileId(PROFILE).build()));
        when(payrollPeriodQuery.stateOf(OCT.id(), WS)).thenReturn(Optional.of(OCT));
        when(payrollPeriodQuery.stateOf(SEP.id(), WS)).thenReturn(Optional.of(SEP));
        when(payrollPeriodQuery.listPeriods(WS)).thenReturn(List.of(
                new PayrollPeriodQuery.PeriodRef(OCT.id(), OCT.name(), OCT.status()),
                new PayrollPeriodQuery.PeriodRef(SEP.id(), SEP.name(), SEP.status())));
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> {
            Invoice i = inv.getArgument(0);
            if (i.getId() == null) {
                i.setId("inv-1");
            }
            return i;
        });
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE)).thenReturn(Optional.of(BillingProfile.builder()
                .id("bp-1").profileName("Default").beneficiaryName("ABC").bankName("Bank").accountNumber("1")
                .currency("USD").profileId(PROFILE).build()));
        when(taskRepository.countByIdInAndInvoiceStatus(anyList(), eq(InvoiceTaskStatus.INVOICED))).thenReturn(0L);
    }

    private static Task task(String id, String periodId) {
        return Task.builder().id(id).title("Task " + id).workspaceId(WS).clientId(1).status("Hoàn tất")
                .jobPriceUSD(BigDecimal.TEN).isArchived(false).version(0)
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).payrollPeriodId(periodId).build();
    }

    private static CreateInvoiceRequest request(String periodId, String... taskIds) {
        return CreateInvoiceRequest.builder().clientId(1).taskIds(List.of(taskIds)).billingProfileId("bp-1")
                .requestedDepositDeduction(BigDecimal.ZERO).payrollPeriodId(periodId).build();
    }

    private void givenTasks(Task... tasks) {
        List<String> ids = java.util.Arrays.stream(tasks).map(Task::getId).toList();
        when(taskRepository.findAllById(ids)).thenReturn(List.of(tasks));
        when(taskRepository.findAllByIdInAndWorkspaceId(ids, WS)).thenReturn(List.of(tasks));
    }

    // ---- unbilled list -----------------------------------------------------------------------------------------------

    @Test
    void unbilled_withoutPeriodId_usesTheEveryPeriodQuery_andNamesEachTasksPeriod() {
        when(taskRepository.findUnbilledTasksByWorkspaceIdAndClientIdIn(WS, List.of(1)))
                .thenReturn(List.of(task("t1", OCT.id()), task("t2", null)));

        List<UnbilledTaskResponse> rows = service.getUnbilledTasks(ADMIN, WS, 1, "  ");

        assertEquals("October 2026", rows.get(0).getPayrollPeriodName());
        assertEquals(OCT.id(), rows.get(0).getPayrollPeriodId());
        assertNull(rows.get(1).getPayrollPeriodName());
        verify(taskRepository, never()).findUnbilledTasksInPeriodByWorkspaceIdAndClientIdIn(any(), any(), eq(true), any());
    }

    @Test
    void unbilled_all_isEveryPeriod_likeTheReports_andIsNeverReadAsAnId() {
        when(taskRepository.findUnbilledTasksByWorkspaceIdAndClientIdIn(WS, List.of(1)))
                .thenReturn(List.of(task("t1", OCT.id()), task("t2", null)));

        assertEquals(2, service.getUnbilledTasks(ADMIN, WS, 1, "ALL").size());
        assertEquals(2, service.getUnbilledTasks(ADMIN, WS, 1, " all ").size());

        verify(taskRepository, never()).findUnbilledTasksInPeriodByWorkspaceIdAndClientIdIn(any(), any(), anyBoolean(), any());
        verify(payrollPeriodQuery, never()).stateOf(anyString(), anyString());
    }

    @Test
    void unbilled_none_asksForTheTasksWithoutAPeriod_withTheSentinel() {
        service.getUnbilledTasks(ADMIN, WS, 1, "None");

        verify(taskRepository).findUnbilledTasksInPeriodByWorkspaceIdAndClientIdIn(WS, List.of(1), true, "");
        verify(payrollPeriodQuery, never()).stateOf(anyString(), anyString());
    }

    @Test
    void unbilled_aPeriodOfThisWorkspace_filtersByIt() {
        service.getUnbilledTasks(ADMIN, WS, 1, " " + OCT.id() + " ");

        verify(taskRepository).findUnbilledTasksInPeriodByWorkspaceIdAndClientIdIn(WS, List.of(1), false, OCT.id());
    }

    @Test
    void unbilled_aPeriodOutsideTheWorkspace_is1603_andNoTaskIsRead() {
        AppException ex = assertThrows(AppException.class, () -> service.getUnbilledTasks(ADMIN, WS, 1, "p-foreign"));

        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, ex.getErrorCode());
        verifyNoInteractions(taskRepository);
    }

    // ---- preview -----------------------------------------------------------------------------------------------------

    @Test
    void preview_aPeriodOutsideTheWorkspace_is1603_beforeAnyTaskIsRead() {
        AppException ex = assertThrows(AppException.class,
                () -> service.calculateInvoicePreview(ADMIN, WS, request("p-foreign", "t1")));

        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, ex.getErrorCode());
        verifyNoInteractions(taskRepository);
    }

    @Test
    void preview_aTaskOutsideTheAskedPeriod_is1608() {
        givenTasks(task("t1", OCT.id()), task("t2", SEP.id()));
        when(taskRepository.countOutsidePayrollPeriodByIdInAndWorkspaceId(List.of("t1", "t2"), WS, OCT.id())).thenReturn(1L);

        AppException ex = assertThrows(AppException.class,
                () -> service.calculateInvoicePreview(ADMIN, WS, request(OCT.id(), "t1", "t2")));

        assertEquals(ErrorCode.FINANCE_TASK_PERIOD_MISMATCH, ex.getErrorCode());
    }

    @Test
    void preview_namesThePeriodCreateWouldStamp() {
        givenTasks(task("t1", SEP.id()), task("t2", SEP.id()));
        InvoicePreviewResponse asked = service.calculateInvoicePreview(ADMIN, WS, request(SEP.id(), "t1", "t2"));
        InvoicePreviewResponse shared = service.calculateInvoicePreview(ADMIN, WS, request(null, "t1", "t2"));

        assertEquals(SEP.id(), asked.getPayrollPeriodId());
        assertEquals("September 2026", asked.getPayrollPeriodName());
        assertEquals(SEP.id(), shared.getPayrollPeriodId(), "no period asked: the one all tasks share");

        givenTasks(task("t1", SEP.id()), task("t3", null));
        assertNull(service.calculateInvoicePreview(ADMIN, WS, request(null, "t1", "t3")).getPayrollPeriodId(),
                "a task without a period: none");
    }

    // ---- create ------------------------------------------------------------------------------------------------------

    @Test
    void create_withAPeriod_claimsInThatPeriod_andStampsIt() {
        givenTasks(task("t1", OCT.id()), task("t2", OCT.id()));
        when(taskRepository.claimUnbilledTasksForInvoiceInPeriod(eq(List.of("t1", "t2")), eq(WS), anyString(), eq(OCT.id())))
                .thenReturn(2);

        InvoiceResponse response = service.createInvoiceRecord(ADMIN, WS, request(OCT.id(), "t1", "t2"));

        assertEquals(OCT.id(), response.getPayrollPeriodId());
        assertEquals("October 2026", response.getPayrollPeriodName());
        ArgumentCaptor<Invoice> saved = ArgumentCaptor.forClass(Invoice.class);
        verify(invoiceRepository, atLeastOnce()).save(saved.capture());
        assertEquals(OCT.id(), saved.getAllValues().get(0).getPayrollPeriodId(), "written on the INSERT");
        verify(taskRepository, never()).claimUnbilledTasksForInvoice(anyCollection(), anyString(), anyString());
    }

    @Test
    void create_aTaskOutsideTheAskedPeriod_is1608_beforeAnythingIsWritten() {
        givenTasks(task("t1", OCT.id()), task("t2", SEP.id()));
        when(taskRepository.countOutsidePayrollPeriodByIdInAndWorkspaceId(List.of("t1", "t2"), WS, OCT.id())).thenReturn(1L);

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN, WS, request(OCT.id(), "t1", "t2")));

        assertEquals(ErrorCode.FINANCE_TASK_PERIOD_MISMATCH, ex.getErrorCode());
        verifyNoInteractions(invoiceRepository, clientBillingService, billingProfileRepository);
    }

    @Test
    void create_theClaimRefusesATaskThatLeftThePeriod_is1608_andNoDepositIsTaken() {
        // The pre-check saw both tasks in October; one moved before the claim (or the id was never there and slipped by).
        givenTasks(task("t1", OCT.id()), task("t2", OCT.id()));
        when(taskRepository.countOutsidePayrollPeriodByIdInAndWorkspaceId(List.of("t1", "t2"), WS, OCT.id()))
                .thenReturn(0L, 1L);
        when(taskRepository.claimUnbilledTasksForInvoiceInPeriod(eq(List.of("t1", "t2")), eq(WS), anyString(), eq(OCT.id())))
                .thenReturn(1);

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN, WS, request(OCT.id(), "t1", "t2")));

        assertEquals(ErrorCode.FINANCE_TASK_PERIOD_MISMATCH, ex.getErrorCode());
        verifyNoInteractions(clientBillingService, invoiceItemRepository);
    }

    @Test
    void create_withoutAPeriod_tasksSharingOne_areClaimedInIt_andTheInvoiceIsStamped() {
        givenTasks(task("t1", SEP.id()), task("t2", SEP.id()));
        when(taskRepository.claimUnbilledTasksForInvoiceInPeriod(eq(List.of("t1", "t2")), eq(WS), anyString(), eq(SEP.id())))
                .thenReturn(2);

        InvoiceResponse response = service.createInvoiceRecord(ADMIN, WS, request(null, "t1", "t2"));

        assertEquals(SEP.id(), response.getPayrollPeriodId());
        assertEquals("September 2026", response.getPayrollPeriodName());
    }

    @Test
    void create_withoutAPeriod_aSharedPeriodThatMovedMeanwhile_isAConcurrentChange_1205() {
        givenTasks(task("t1", SEP.id()), task("t2", SEP.id()));
        when(taskRepository.claimUnbilledTasksForInvoiceInPeriod(eq(List.of("t1", "t2")), eq(WS), anyString(), eq(SEP.id())))
                .thenReturn(1);

        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN, WS, request(null, "t1", "t2")));

        assertEquals(ErrorCode.FINANCE_CONCURRENT_INVOICE, ex.getErrorCode());
        verify(taskRepository, never()).countOutsidePayrollPeriodByIdInAndWorkspaceId(anyCollection(), anyString(), anyString());
        verifyNoInteractions(clientBillingService);
    }

    @Test
    void create_withoutAPeriod_mixedOrMissingPeriods_useThePlainClaim_andStampNothing() {
        givenTasks(task("t1", OCT.id()), task("t2", SEP.id()));
        when(taskRepository.claimUnbilledTasksForInvoice(eq(List.of("t1", "t2")), eq(WS), anyString())).thenReturn(2);

        InvoiceResponse mixed = service.createInvoiceRecord(ADMIN, WS, request(null, "t1", "t2"));

        assertNull(mixed.getPayrollPeriodId());
        assertNull(mixed.getPayrollPeriodName());
        verify(taskRepository, never()).claimUnbilledTasksForInvoiceInPeriod(anyCollection(), anyString(), anyString(),
                anyString());
    }

    @Test
    void create_aPeriodOutsideTheWorkspace_is1603_andNothingIsReadOrWritten() {
        AppException ex = assertThrows(AppException.class,
                () -> service.createInvoiceRecord(ADMIN, WS, request("p-foreign", "t1")));

        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, ex.getErrorCode());
        verifyNoInteractions(taskRepository, invoiceRepository, clientBillingService, billingProfileRepository);
    }

    // ---- invoice list, void ------------------------------------------------------------------------------------------

    @Test
    void invoiceList_filtersByPeriodOrNone_andNamesThePeriods() {
        Invoice inOct = Invoice.builder().id("i1").payrollPeriodId(OCT.id()).status(InvoiceStatus.SENT).build();
        Invoice none = Invoice.builder().id("i2").status(InvoiceStatus.SENT).build();
        when(invoiceRepository.findByWorkspaceIdAndClientIdOrderByIssueDateDesc(WS, 1)).thenReturn(List.of(inOct, none));
        when(invoiceRepository.findByWorkspaceIdAndClientIdAndPayrollPeriodIdOrderByIssueDateDesc(WS, 1, OCT.id()))
                .thenReturn(List.of(inOct));
        when(invoiceRepository.findByWorkspaceIdAndClientIdAndPayrollPeriodIdIsNullOrderByIssueDateDesc(WS, 1))
                .thenReturn(List.of(none));

        List<InvoiceResponse> all = service.getClientInvoices(ADMIN, WS, 1);
        assertEquals("October 2026", all.get(0).getPayrollPeriodName());
        assertNull(all.get(1).getPayrollPeriodName());
        assertEquals(List.of("i1"), service.getClientInvoices(ADMIN, WS, 1, OCT.id()).stream().map(InvoiceResponse::getId).toList());
        assertEquals(List.of("i2"), service.getClientInvoices(ADMIN, WS, 1, "none").stream().map(InvoiceResponse::getId).toList());
        assertEquals(List.of("i1", "i2"), service.getClientInvoices(ADMIN, WS, 1, "All").stream().map(InvoiceResponse::getId).toList(),
                "'all' (any case) = every period, the word the reports take");
        AppException ex = assertThrows(AppException.class, () -> service.getClientInvoices(ADMIN, WS, 1, "p-foreign"));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void void_keepsAndNamesTheInvoicesPeriod() {
        Invoice invoice = Invoice.builder().id("i1").workspaceId(WS).clientId(1).payrollPeriodId(SEP.id())
                .status(InvoiceStatus.SENT).clientDepositDeducted(BigDecimal.ZERO).build();
        when(invoiceRepository.findByIdAndWorkspaceId("i1", WS)).thenReturn(Optional.of(invoice));

        InvoiceResponse voided = service.voidInvoice(ADMIN, WS, "i1");

        assertEquals("VOID", voided.getStatus());
        assertEquals(SEP.id(), voided.getPayrollPeriodId());
        assertEquals("September 2026", voided.getPayrollPeriodName());
    }
}
