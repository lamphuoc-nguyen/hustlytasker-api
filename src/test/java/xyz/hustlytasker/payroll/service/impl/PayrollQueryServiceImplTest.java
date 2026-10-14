package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.payroll.dto.response.MyPendingPayResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodDetailResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.payroll.util.PayrollFolderPaths;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — pure Mockito, {@link PayrollQueryServiceImpl}: the Salary page of a period (snapshot recipients,
 * not members — H2; live figures of an OPEN period), the "Changes after lock" rules (Q2=A), the caller's own history with
 * REVERTED rows (Q5=A) and "My pay".
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollQueryServiceImplTest {

    private static final String WS = "ws-1";
    private static final String PERIOD_ID = "october";
    private static final String ADMIN = "admin-1";
    private static final String ED_A = "editor-a";
    private static final String ED_REMOVED = "editor-removed";

    @Mock private PayrollAccessGuard accessGuard;
    @Mock private EntitlementsService entitlementsService;
    @Mock private PayrollPeriodRepository payrollPeriodRepository;
    @Mock private PayrollPeriodItemRepository itemRepository;
    @Mock private PayrollRepository payrollRepository;
    @Mock private MonthlyBonusRepository monthlyBonusRepository;
    @Mock private PayoutCurrencyRepository payoutCurrencyRepository;
    @Mock private TaskRepository taskRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private UserRepository userRepository;
    @Mock private FxRateService fxRateService;
    @Mock private PayrollFolderPaths payrollFolderPaths;

    private PayrollQueryServiceImpl service;
    private PayrollPeriod period;

    @BeforeEach
    void setUp() {
        service = new PayrollQueryServiceImpl(accessGuard, entitlementsService, payrollPeriodRepository, itemRepository,
                payrollRepository, monthlyBonusRepository, payoutCurrencyRepository,
                taskRepository, workspaceMemberRepository, userRepository, fxRateService, payrollFolderPaths);
        Workspace workspace = Workspace.builder().id(WS).profileId("profile-1").status(WorkspaceStatus.ACTIVE).build();
        when(accessGuard.requirePayrollReader(ADMIN, WS)).thenReturn(workspace);
        when(accessGuard.requireMember(anyString(), eq(WS))).thenReturn(workspace);
        period = PayrollPeriod.builder().id(PERIOD_ID).workspaceId(WS).name("October 2026")
                .status(PayrollPeriodStatus.LOCKED).version(1).build();
        when(accessGuard.loadPeriod(WS, PERIOD_ID)).thenAnswer(inv -> period);
        when(fxRateService.current()).thenReturn(new FxRates(Map.of(BillingCurrency.USD, new BigDecimal("26000")),
                Instant.parse("2026-10-12T00:00:00Z"), true));
        when(workspaceMemberRepository.findByWorkspaceId(WS)).thenReturn(List.of(
                WorkspaceMember.builder().userId(ADMIN).workspaceId(WS).build(),
                WorkspaceMember.builder().userId(ED_A).workspaceId(WS).build()));
        when(userRepository.findAllById(anyCollection())).thenReturn(List.of(
                User.builder().id(ED_A).username("a").nickname("Anh").build(),
                User.builder().id(ED_REMOVED).username("gone").build()));
        when(payoutCurrencyRepository.findByWorkspaceId(WS)).thenReturn(List.of());
        when(payoutCurrencyRepository.findByWorkspaceIdAndUserId(anyString(), anyString())).thenReturn(Optional.empty());
        when(taskRepository.sumValueByAssigneeIdForStatusesInPeriod(anyString(), anyString(), anyCollection())).thenReturn(List.of());
        when(taskRepository.findPayrollSnapshotRows(anyString(), anyString(), anyCollection())).thenReturn(List.of());
        when(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByUserIdAscCreatedAtDesc(WS, PERIOD_ID)).thenReturn(List.of());
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(WS, PERIOD_ID))
                .thenReturn(List.of());
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(anyString(), anyString(), any())).thenReturn(List.of());
        when(taskRepository.findAllById(anyCollection())).thenReturn(List.of());
        when(payrollFolderPaths.forTasks(anyString(), anyCollection(), anyCollection()))
                .thenReturn(new PayrollFolderPaths(null, null).forTasks(WS, List.of(), List.of()));
    }

    private static PayrollPeriodItem taskItem(String id, String assignee, String value, String brand, String project) {
        return PayrollPeriodItem.builder().id(id).payrollPeriodId(PERIOD_ID).workspaceId(WS).kind(PayrollPeriodItemKind.TASK)
                .taskId("task-" + id).assigneeId(assignee).valueVnd(new BigDecimal(value)).title("T " + id)
                .brandName(brand).projectName(project).clientId(project != null ? 2 : 1).build();
    }

    private static Task liveTask(String id, String assignee, String status, String value, String periodId) {
        return Task.builder().id(id).workspaceId(WS).assigneeId(assignee).status(status).value(new BigDecimal(value))
                .payrollPeriodId(periodId).title("live " + id).build();
    }

    // ---------------------------------------------------------------------------------------------------- Salary page

    /** H2 — a snapshot pays its people: a removed editor is a row (NOT_A_MEMBER), a member without pay is not. */
    @Test
    void lockedPeriod_recipientsComeFromTheSnapshot_notFromTheMembers() {
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(WS, PERIOD_ID)).thenReturn(List.of(
                taskItem("i1", ED_A, "1000000", "Ronda", "Tháng 10"),
                taskItem("i2", ED_A, "500000", "Ronda", "Tháng 10"),
                taskItem("i3", ED_A, "250000", "Leo Nieto", null),
                taskItem("i4", ED_REMOVED, "300000", "Ronda", null),
                PayrollPeriodItem.builder().id("adj").payrollPeriodId(PERIOD_ID).workspaceId(WS)
                        .kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(ED_A).valueVnd(new BigDecimal("-50000"))
                        .reason("late").build()));
        when(taskRepository.findAllById(anyCollection())).thenReturn(List.of(
                liveTask("task-i1", ED_A, TaskStatusCatalog.COMPLETED, "1000000", PERIOD_ID),
                liveTask("task-i2", ED_A, TaskStatusCatalog.COMPLETED, "500000", PERIOD_ID),
                liveTask("task-i3", ED_A, TaskStatusCatalog.COMPLETED, "250000", PERIOD_ID),
                liveTask("task-i4", ED_REMOVED, TaskStatusCatalog.COMPLETED, "300000", PERIOD_ID)));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                MonthlyBonus.builder().userId(ED_A).workspaceId(WS).payrollPeriodId(PERIOD_ID).rank(1)
                        .revenue(new BigDecimal("1750000")).bonusPercent(BigDecimal.TEN).bonusAmount(new BigDecimal("175000"))
                        .calculatedAt(LocalDateTime.now()).build()));

        PayrollPeriodDetailResponse page = service.getPeriodDetail(ADMIN, WS, PERIOD_ID);

        assertEquals("SNAPSHOT", page.getSource());
        assertEquals(2, page.getEditors().size(), "the admin (a member with nothing in the snapshot) is not listed");
        PayrollPeriodDetailResponse.EditorRow a = page.getEditors().get(0);
        assertEquals(ED_A, a.getUserId());
        assertEquals(new BigDecimal("1750000"), a.getCompletedRevenue());
        assertEquals(new BigDecimal("-50000"), a.getAdjustmentTotal());
        assertEquals(new BigDecimal("1700000"), a.getBase());
        assertEquals(new BigDecimal("175000"), a.getBonusAmount());
        assertEquals(new BigDecimal("1875000"), a.getTotal());
        assertEquals("UNPAID", a.getPaymentStatus());
        assertEquals(List.of(), a.getUnpaidReasons());
        assertEquals(2, a.getBreakdown().size());
        assertEquals("Ronda", a.getBreakdown().get(0).getBrandName());
        assertEquals("Tháng 10", a.getBreakdown().get(0).getProjectName());
        assertEquals(2L, a.getBreakdown().get(0).getTaskCount());
        assertEquals(new BigDecimal("1500000"), a.getBreakdown().get(0).getTotalVnd());
        assertEquals(1, a.getAdjustments().size());

        PayrollPeriodDetailResponse.EditorRow removed = page.getEditors().get(1);
        assertEquals(ED_REMOVED, removed.getUserId());
        assertFalse(removed.getMember());
        assertEquals(List.of("NOT_A_MEMBER"), removed.getUnpaidReasons());
        assertEquals(0, page.getDiscrepancyCount());
        assertEquals(new BigDecimal("2175000"), page.getTotals().getTotal());
        assertEquals(2, page.getTotals().getUnpaidCount());
    }

    @Test
    void lockedPeriod_paidAndRevertedRows_givePaymentStatusAndHistory_andChangesFlagTheEditor() {
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(WS, PERIOD_ID)).thenReturn(List.of(
                taskItem("i1", ED_A, "100", "Ronda", null), taskItem("i2", ED_REMOVED, "200", "Ronda", null)));
        // i2's task was reopened after the lock.
        when(taskRepository.findAllById(anyCollection())).thenReturn(List.of(
                liveTask("task-i1", ED_A, TaskStatusCatalog.COMPLETED, "100", PERIOD_ID),
                liveTask("task-i2", ED_REMOVED, TaskStatusCatalog.REVISION, "200", PERIOD_ID)));
        Payroll paid = Payroll.builder().id("p2").userId(ED_A).workspaceId(WS).payrollPeriodId(PERIOD_ID).baseSalary(BigDecimal.TEN)
                .bonus(BigDecimal.ZERO).totalAmount(new BigDecimal("100")).status(Payroll.STATUS_PAID).build();
        Payroll reverted = Payroll.builder().id("p1").userId(ED_A).workspaceId(WS).payrollPeriodId(PERIOD_ID).baseSalary(BigDecimal.ONE)
                .bonus(BigDecimal.ZERO).totalAmount(BigDecimal.ONE).status(Payroll.STATUS_REVERTED).revertReason("typo").build();
        Payroll revertedOnly = Payroll.builder().id("p3").userId(ED_REMOVED).workspaceId(WS).payrollPeriodId(PERIOD_ID)
                .baseSalary(BigDecimal.ONE).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.ONE).status(Payroll.STATUS_REVERTED).build();
        when(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByUserIdAscCreatedAtDesc(WS, PERIOD_ID))
                .thenReturn(List.of(paid, reverted, revertedOnly));

        PayrollPeriodDetailResponse page = service.getPeriodDetail(ADMIN, WS, PERIOD_ID);

        PayrollPeriodDetailResponse.EditorRow a = row(page, ED_A);
        assertEquals("PAID", a.getPaymentStatus());
        assertEquals("p2", a.getPayment().getId());
        assertEquals(2, a.getPayments().size());
        assertTrue(a.getUnpaidReasons().isEmpty());
        PayrollPeriodDetailResponse.EditorRow r = row(page, ED_REMOVED);
        assertEquals("REVERTED", r.getPaymentStatus());
        assertNull(r.getPayment());
        assertEquals(List.of("PAYMENT_REVERTED", "CHANGED_AFTER_LOCK", "NOT_A_MEMBER"), r.getUnpaidReasons());
        assertEquals(1, page.getDiscrepancyCount());
        assertEquals(new BigDecimal("100"), page.getTotals().getPaid());
    }

    /**
     * Round A2 (owner Q3): with penalty points gone, NOTHING_TO_PAY is left for one case — a person listed only because of a
     * payment row (here a reverted legacy one) who has nothing in the snapshot. The Salary page never reads MonthlyRank.
     */
    @Test
    void lockedPeriod_aPersonWithOnlyAPaymentRow_isNothingToPay() {
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(WS, PERIOD_ID)).thenReturn(List.of(
                taskItem("i1", ED_A, "100", "Ronda", null)));
        when(taskRepository.findAllById(anyCollection())).thenReturn(List.of(
                liveTask("task-i1", ED_A, TaskStatusCatalog.COMPLETED, "100", PERIOD_ID)));
        Payroll revertedOnly = Payroll.builder().id("p9").userId(ED_REMOVED).workspaceId(WS).payrollPeriodId(PERIOD_ID)
                .baseSalary(BigDecimal.ONE).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.ONE).status(Payroll.STATUS_REVERTED).build();
        when(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByUserIdAscCreatedAtDesc(WS, PERIOD_ID))
                .thenReturn(List.of(revertedOnly));

        PayrollPeriodDetailResponse page = service.getPeriodDetail(ADMIN, WS, PERIOD_ID);

        assertEquals(2, page.getEditors().size());
        assertEquals(List.of(), row(page, ED_A).getUnpaidReasons());
        assertEquals(List.of("PAYMENT_REVERTED", "NOTHING_TO_PAY", "NOT_A_MEMBER"), row(page, ED_REMOVED).getUnpaidReasons());
    }

    /** OPEN: live from the period's Completed tasks; every member is listed; nobody is payable yet. */
    @Test
    void openPeriod_isLive_listsTheMembers_andSaysPeriodOpen() {
        period.setStatus(PayrollPeriodStatus.OPEN);
        TaskRepository.PayrollSnapshotRow done = mock(TaskRepository.PayrollSnapshotRow.class);
        when(done.getAssigneeId()).thenReturn(ED_A);
        when(done.getValue()).thenReturn(new BigDecimal("750000"));
        when(taskRepository.findPayrollSnapshotRows(WS, PERIOD_ID, TaskStatusCatalog.SALARY_COMPLETED)).thenReturn(List.of(done));
        TaskRepository.AssigneeRevenueProjection pending = mock(TaskRepository.AssigneeRevenueProjection.class);
        when(pending.getAssigneeId()).thenReturn(ED_A);
        when(pending.getTaskCount()).thenReturn(2L);
        when(pending.getTotalValue()).thenReturn(new BigDecimal("300000"));
        when(taskRepository.sumValueByAssigneeIdForStatusesInPeriod(WS, PERIOD_ID, TaskStatusCatalog.PENDING_PAY))
                .thenReturn(List.of(pending));

        PayrollPeriodDetailResponse page = service.getPeriodDetail(ADMIN, WS, PERIOD_ID);

        assertEquals("LIVE", page.getSource());
        assertEquals(2, page.getEditors().size());
        PayrollPeriodDetailResponse.EditorRow a = row(page, ED_A);
        assertEquals(new BigDecimal("750000"), a.getCompletedRevenue());
        assertEquals(new BigDecimal("300000"), a.getPendingRevenue());
        assertEquals(2L, a.getPendingTaskCount());
        assertNull(a.getBonus());
        assertEquals(List.of("PERIOD_OPEN"), a.getUnpaidReasons());
        assertEquals(List.of("PERIOD_OPEN"), row(page, ADMIN).getUnpaidReasons());
        verifyNoInteractions(monthlyBonusRepository);
    }

    @Test
    void periodDetail_aForeignOrUnknownPeriodIs1603() {
        doThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND)).when(accessGuard).loadPeriod(WS, "nope");
        AppException ex = assertThrows(AppException.class, () -> service.getPeriodDetail(ADMIN, WS, "nope"));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, ex.getErrorCode());
    }

    private static PayrollPeriodDetailResponse.EditorRow row(PayrollPeriodDetailResponse page, String userId) {
        return page.getEditors().stream().filter(r -> userId.equals(r.getUserId())).findFirst().orElseThrow();
    }

    // ---------------------------------------------------------------------------------------------- changes after lock

    @Test
    void changesAfterLock_detectsEveryKindOfChange() {
        List<PayrollPeriodItem> items = List.of(
                taskItem("same", ED_A, "100", null, null),
                taskItem("value", ED_A, "100", null, null),
                taskItem("reopened", ED_A, "100", null, null),
                taskItem("reassigned", ED_A, "100", null, null),
                taskItem("deleted", ED_A, "100", null, null),
                taskItem("moved", ED_A, "100", null, null));
        when(taskRepository.findAllById(anyCollection())).thenReturn(List.of(
                liveTask("task-same", ED_A, TaskStatusCatalog.COMPLETED, "100.000", PERIOD_ID),
                liveTask("task-value", ED_A, TaskStatusCatalog.COMPLETED, "120", PERIOD_ID),
                liveTask("task-reopened", ED_A, TaskStatusCatalog.REVISION, "100", PERIOD_ID),
                liveTask("task-reassigned", "someone-else", TaskStatusCatalog.COMPLETED, "100", PERIOD_ID),
                liveTask("task-moved", ED_A, TaskStatusCatalog.COMPLETED, "100", "november")));

        Map<String, List<String>> kinds = service.changesAfterLock(WS, items).stream()
                .collect(java.util.stream.Collectors.toMap(c -> c.item().getId(), PayrollQueryServiceImpl.Change::kinds));

        assertEquals(Map.of(
                "value", List.of("VALUE_CHANGED"),
                "reopened", List.of("NOT_COMPLETED"),
                "reassigned", List.of("ASSIGNEE_CHANGED"),
                "deleted", List.of("TASK_DELETED"),
                "moved", List.of("PERIOD_CHANGED")), kinds);
    }

    /** Round D (review finding): a made-up change that was undone since is listed (CHANGE_UNDONE) — else nothing shows it. */
    @Test
    void changesAfterLock_aMadeUpRowThatMatchesItsTaskAgain_isChangeUndone_onlyWhenMadeUp() {
        List<PayrollPeriodItem> items = List.of(taskItem("back", ED_A, "100", null, null),
                taskItem("never-changed", ED_A, "100", null, null));
        when(taskRepository.findAllById(anyCollection())).thenReturn(List.of(
                liveTask("task-back", ED_A, TaskStatusCatalog.COMPLETED, "100", PERIOD_ID),
                liveTask("task-never-changed", ED_A, TaskStatusCatalog.COMPLETED, "100", PERIOD_ID)));

        Map<String, List<String>> kinds = service.changesAfterLock(WS, items, java.util.Set.of("back")).stream()
                .collect(java.util.stream.Collectors.toMap(c -> c.item().getId(), PayrollQueryServiceImpl.Change::kinds));

        assertEquals(Map.of("back", List.of("CHANGE_UNDONE")), kinds);
    }

    @Test
    void discrepancies_changeUndone_carriesItsAdjustment_andTheDeltaTakesTheMakeUpBack() {
        PayrollPeriodItem back = taskItem("back", ED_A, "300000", null, null);
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(WS, PERIOD_ID, PayrollPeriodItemKind.TASK))
                .thenReturn(List.of(back));
        when(taskRepository.findAllById(anyCollection())).thenReturn(List.of(
                liveTask("task-back", ED_A, TaskStatusCatalog.COMPLETED, "300000", PERIOD_ID)));
        PayrollPeriodItem makeUp = PayrollPeriodItem.builder().id("adj-1").payrollPeriodId("p-nov").workspaceId(WS)
                .kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(ED_A).valueVnd(new BigDecimal("-300000"))
                .reason("reopened after close").sourceItemId("back").build();
        when(itemRepository.findAdjustmentsAgainstPeriod(WS, PERIOD_ID)).thenReturn(List.of(makeUp));
        when(payrollPeriodRepository.findAllById(anyCollection())).thenReturn(List.of(
                PayrollPeriod.builder().id("p-nov").workspaceId(WS).name("November 2026").status(PayrollPeriodStatus.OPEN).build()));

        var response = service.getDiscrepancies(ADMIN, WS, PERIOD_ID);

        assertEquals(1, response.getCount());
        var row = response.getDiscrepancies().get(0);
        assertEquals(List.of("CHANGE_UNDONE"), row.getKinds());
        assertEquals(0, new BigDecimal("300000").compareTo(row.getDeltaVnd()));
        assertEquals("adj-1", row.getAdjustment().getId());
        assertEquals("November 2026", row.getAdjustment().getPeriodName());

        // The Salary page counts it too.
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(WS, PERIOD_ID))
                .thenReturn(List.of(back));
        assertEquals(1, service.getPeriodDetail(ADMIN, WS, PERIOD_ID).getDiscrepancyCount());
    }

    // ------------------------------------------------------------------------------------------------------- my pay

    @Test
    void myHistory_listsPaidAndRevertedRows_withTheirPeriodName_neverLegacyUnpaid() {
        when(payrollRepository.findByUserIdOrderByCreatedAtDescIdDesc(ED_A)).thenReturn(List.of(
                Payroll.builder().id("new").userId(ED_A).workspaceId(WS).payrollPeriodId(PERIOD_ID).status(Payroll.STATUS_PAID)
                        .totalAmount(BigDecimal.TEN).build(),
                Payroll.builder().id("undone").userId(ED_A).workspaceId(WS).payrollPeriodId(PERIOD_ID)
                        .status(Payroll.STATUS_REVERTED).totalAmount(BigDecimal.ONE).revertReason("typo").build(),
                Payroll.builder().id("legacy").userId(ED_A).workspaceId(WS).payrollPeriodId(PERIOD_ID)
                        .status(Payroll.STATUS_UNPAID).totalAmount(BigDecimal.ONE).build()));
        when(payrollPeriodRepository.findAllById(anyCollection())).thenReturn(List.of(period));

        List<PayrollResponse> history = service.getMyPayrollHistory(ED_A);

        assertEquals(List.of("new", "undone"), history.stream().map(PayrollResponse::getId).toList());
        assertEquals("October 2026", history.get(0).getPeriodName());
        assertEquals(WS, history.get(0).getWorkspaceId());
        assertEquals("typo", history.get(1).getRevertReason());
    }

    @Test
    void myPending_withoutAnOpenPeriod_isAllZeros() {
        when(payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(eq(WS), anyCollection()))
                .thenReturn(Optional.empty());

        MyPendingPayResponse mine = service.getMyPendingPay(ED_A, WS, null);

        assertNull(mine.getPayrollPeriodId());
        assertEquals(0L, mine.getPendingTaskCount());
        assertEquals(0, BigDecimal.ZERO.compareTo(mine.getApprovedPayout()));
        assertFalse(mine.getPaid());
    }

    /** Own numbers only: other editors' Completed tasks of the period never count, and nothing leaks into the brands. */
    @Test
    void myPending_openPeriod_approvedIsTheCallersCompletedTasksOnly() {
        period.setStatus(PayrollPeriodStatus.OPEN);
        TaskRepository.PayrollSnapshotRow mine = mock(TaskRepository.PayrollSnapshotRow.class);
        when(mine.getAssigneeId()).thenReturn(ED_A);
        when(mine.getValue()).thenReturn(new BigDecimal("400000"));
        TaskRepository.PayrollSnapshotRow theirs = mock(TaskRepository.PayrollSnapshotRow.class);
        when(theirs.getAssigneeId()).thenReturn("someone-else");
        when(theirs.getValue()).thenReturn(new BigDecimal("9000000"));
        when(taskRepository.findPayrollSnapshotRows(WS, PERIOD_ID, TaskStatusCatalog.SALARY_COMPLETED))
                .thenReturn(List.of(mine, theirs));

        MyPendingPayResponse response = service.getMyPendingPay(ED_A, WS, PERIOD_ID);

        assertEquals(PERIOD_ID, response.getPayrollPeriodId());
        assertEquals("OPEN", response.getPeriodStatus());
        assertEquals(1L, response.getApprovedTaskCount());
        assertEquals(new BigDecimal("400000"), response.getApprovedRevenue());
        assertEquals(1, response.getApprovedByBrand().size());
        assertEquals(new BigDecimal("400000"), response.getApprovedByBrand().get(0).getRevenue());
    }

    /** Round D (review finding): an OPEN period's adjustments count in My pay as on the Salary page — not as tasks. */
    @Test
    void myPending_openPeriod_countsTheCallersAdjustmentsToo() {
        period.setStatus(PayrollPeriodStatus.OPEN);
        TaskRepository.PayrollSnapshotRow mine = mock(TaskRepository.PayrollSnapshotRow.class);
        when(mine.getAssigneeId()).thenReturn(ED_A);
        when(mine.getValue()).thenReturn(new BigDecimal("1000000"));
        when(taskRepository.findPayrollSnapshotRows(WS, PERIOD_ID, TaskStatusCatalog.SALARY_COMPLETED)).thenReturn(List.of(mine));
        when(itemRepository.findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(WS, PERIOD_ID, ED_A))
                .thenReturn(List.of(PayrollPeriodItem.builder().id("adj").payrollPeriodId(PERIOD_ID).workspaceId(WS)
                        .kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(ED_A).valueVnd(new BigDecimal("-200000"))
                        .reason("one cut redone for free").build()));

        MyPendingPayResponse response = service.getMyPendingPay(ED_A, WS, PERIOD_ID);

        assertEquals(1L, response.getApprovedTaskCount());
        assertEquals(0, new BigDecimal("800000").compareTo(response.getApprovedRevenue()));
        assertEquals(0, new BigDecimal("800000").compareTo(response.getApprovedPayout()));
    }
}
