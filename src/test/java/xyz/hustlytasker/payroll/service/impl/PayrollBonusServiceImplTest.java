package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodLockResponse;
import xyz.hustlytasker.payroll.entity.BonusTier;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.BonusTierRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.payroll.util.PayrollFolderPaths;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — Lock / Unlock of one period (plan §4.5), pure Mockito: the advisory lock is taken before the
 * period is read, every refusal writes nothing, the snapshot/ranks/bonuses carry the right figures, and the Unlock audit
 * stays bare (a failed audit rolls the Unlock back). The real-database behaviour (concurrency, FKs, folder names) is in
 * {@code PayrollPeriodLifecycleIntegrationTest}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollBonusServiceImplTest {

    private static final String WS = "ws-1";
    private static final String PROFILE = "profile-1";
    private static final String CALLER = "admin-1";
    private static final String PERIOD = "period-1";

    @Mock private PayrollAccessGuard accessGuard;
    @Mock private PayrollPeriodRepository payrollPeriodRepository;
    @Mock private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Mock private TaskRepository taskRepository;
    @Mock private BonusTierRepository bonusTierRepository;
    @Mock private MonthlyRankRepository monthlyRankRepository;
    @Mock private MonthlyBonusRepository monthlyBonusRepository;
    @Mock private PayrollRepository payrollRepository;
    @Mock private PayoutCurrencyRepository payoutCurrencyRepository;
    @Mock private PayrollFolderPaths payrollFolderPaths;
    @Mock private AuditLogService auditLogService;

    private final Clock clock = Clock.fixed(Instant.parse("2026-10-12T03:00:00Z"), ZoneId.of("Asia/Ho_Chi_Minh"));
    private PayrollBonusServiceImpl service;
    private PayrollPeriod period;

    record Row(String getId, String getAssigneeId, BigDecimal getValue, String getEditorCurrency, BigDecimal getEditorAmount,
               String getTitle, Integer getClientId, String getProjectFolderId, LocalDateTime getCompletedAt)
            implements TaskRepository.PayrollSnapshotRow {
    }

    @BeforeEach
    void setUp() {
        service = new PayrollBonusServiceImpl(accessGuard, payrollPeriodRepository, payrollPeriodItemRepository, taskRepository,
                bonusTierRepository, monthlyRankRepository, monthlyBonusRepository, payrollRepository,
                payoutCurrencyRepository, payrollFolderPaths, auditLogService, clock);
        when(accessGuard.requireWriter(CALLER, WS)).thenReturn(Workspace.builder().id(WS).profileId(PROFILE).build());
        period = PayrollPeriod.builder().id(PERIOD).workspaceId(WS).profileId(PROFILE).name("October 2026")
                .status(PayrollPeriodStatus.OPEN).version(3).build();
        when(accessGuard.loadPeriod(WS, PERIOD)).thenReturn(period);
        when(payrollPeriodRepository.findById(PERIOD)).thenReturn(Optional.of(period));
        when(payrollPeriodRepository.casLock(eq(PERIOD), any(), eq(CALLER), eq(3))).thenReturn(1);
        when(payrollPeriodRepository.casUnlock(eq(PERIOD), any(), eq(3))).thenReturn(1);
        when(payrollPeriodItemRepository.findTaskIdsHoldingTaskItem(anyCollection())).thenReturn(List.of());
        PayrollFolderPaths.Resolver resolver = mock(PayrollFolderPaths.Resolver.class);
        when(resolver.of(any(), any())).thenAnswer(inv -> new PayrollFolderPaths.Path(inv.getArgument(0), "Project X", "Brand Y",
                "Project X", inv.getArgument(1), inv.getArgument(1) != null ? "Edit" : null));
        when(payrollFolderPaths.forTasks(eq(WS), anyCollection(), anyCollection())).thenReturn(resolver);
        when(payrollPeriodItemRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(monthlyRankRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(monthlyBonusRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
    }

    private void rows(Row... rows) {
        when(taskRepository.findPayrollSnapshotRows(WS, PERIOD, TaskStatusCatalog.SALARY_COMPLETED)).thenReturn(List.of(rows));
    }

    private static Row row(String id, String assignee, String value, String folder) {
        return new Row(id, assignee, new BigDecimal(value), "USD", new BigDecimal("4"), "Title " + id, 7, folder,
                LocalDateTime.of(2026, 10, 1, 9, 0));
    }

    // ---- Lock ---------------------------------------------------------------------------------------------------

    @Test
    void lock_takesThePeriodLockBeforeReadingIt_thenSnapshotsAndLocksLast() {
        rows(row("t1", "ed-a", "100", "f1"));

        service.lock(CALLER, WS, PERIOD);

        InOrder order = inOrder(accessGuard, taskRepository, payrollPeriodItemRepository, payrollPeriodRepository);
        order.verify(accessGuard).requireWriter(CALLER, WS);
        order.verify(accessGuard).lockPeriod(PERIOD);
        order.verify(accessGuard).loadPeriod(WS, PERIOD);
        order.verify(taskRepository).findPayrollSnapshotRows(WS, PERIOD, TaskStatusCatalog.SALARY_COMPLETED);
        order.verify(payrollPeriodItemRepository).saveAll(anyList());
        order.verify(payrollPeriodRepository).casLock(eq(PERIOD), any(), eq(CALLER), eq(3));
        verify(auditLogService).record(WS, PROFILE, CALLER, "payroll.bonus_calculated", "PayrollPeriod", PERIOD);
    }

    @Test
    void lock_snapshot_ranks_andTieredBonuses() {
        rows(row("t1", "ed-a", "100", "f1"), row("t2", "ed-a", "50", null), row("t3", "ed-b", "150", "f1"),
                row("t4", "ed-c", "20", null));
        when(payoutCurrencyRepository.findByWorkspaceId(WS))
                .thenReturn(List.of(PayoutCurrency.builder().workspaceId(WS).userId("ed-b").currency("USD").build()));
        when(bonusTierRepository.findByProfileIdOrderByRankAsc(PROFILE)).thenReturn(List.of(
                BonusTier.builder().profileId(PROFILE).rank(1).enabled(true).percent(new BigDecimal("10")).build(),
                BonusTier.builder().profileId(PROFILE).rank(2).enabled(false).percent(new BigDecimal("50")).build(),
                BonusTier.builder().profileId(PROFILE).rank(3).enabled(true).percent(new BigDecimal("5")).build()));

        PayrollPeriodLockResponse response = service.lock(CALLER, WS, PERIOD);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PayrollPeriodItem>> items = ArgumentCaptor.forClass(List.class);
        verify(payrollPeriodItemRepository).saveAll(items.capture());
        assertEquals(4, items.getValue().size());
        PayrollPeriodItem first = items.getValue().get(0);
        assertEquals(PayrollPeriodItemKind.TASK, first.getKind());
        assertEquals("t1", first.getTaskId());
        assertEquals(WS, first.getWorkspaceId());
        assertEquals(PERIOD, first.getPayrollPeriodId());
        assertEquals("ed-a", first.getAssigneeId());
        assertEquals(0, new BigDecimal("100").compareTo(first.getValueVnd()));
        assertEquals("USD", first.getEditorCurrency());
        assertEquals("Brand Y", first.getBrandName());
        assertEquals("Project X", first.getProjectName());
        assertEquals("f1", first.getProjectFolderId());
        assertEquals("Edit", first.getProjectFolderName());
        assertEquals(LocalDateTime.of(2026, 10, 1, 9, 0), first.getCompletedAt());
        assertFalse(first.getReconstructed());
        assertEquals(CALLER, first.getCreatedById());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<MonthlyRank>> ranks = ArgumentCaptor.forClass(List.class);
        verify(monthlyRankRepository).saveAll(ranks.capture());
        // ed-b 150 (1 task), ed-a 150 (2 tasks) -> tie on base: more tasks first -> ed-a, ed-b, ed-c. Round A2: the snapshot's
        // editors only — no penalty, no grade, no penalty-only row.
        assertEquals(List.of("ed-a", "ed-b", "ed-c"), ranks.getValue().stream().map(MonthlyRank::getUserId).toList());
        MonthlyRank a = ranks.getValue().get(0);
        assertEquals(0, new BigDecimal("150").compareTo(a.getBaseVnd()));
        assertEquals(2, a.getTotalTasks());
        assertEquals("VND", a.getPayoutCurrency());
        assertEquals(PERIOD, a.getPayrollPeriodId());
        assertNull(a.getMonth(), "an app-made period has no legacy month");
        assertEquals("USD", ranks.getValue().get(1).getPayoutCurrency());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<MonthlyBonus>> bonuses = ArgumentCaptor.forClass(List.class);
        verify(monthlyBonusRepository).saveAll(bonuses.capture());
        assertEquals(2, bonuses.getValue().size(), "tier 2 disabled: ed-b gets nothing, tier 3 goes to ed-c");
        assertEquals("ed-a", bonuses.getValue().get(0).getUserId());
        assertEquals(1, bonuses.getValue().get(0).getRank());
        assertEquals(0, new BigDecimal("15").compareTo(bonuses.getValue().get(0).getBonusAmount()));
        assertEquals("ed-c", bonuses.getValue().get(1).getUserId());
        assertEquals(3, bonuses.getValue().get(1).getRank());
        assertEquals(0, new BigDecimal("1").compareTo(bonuses.getValue().get(1).getBonusAmount()));
        assertEquals(PERIOD, bonuses.getValue().get(1).getPayrollPeriodId());

        assertEquals(4, response.getSnapshotTaskCount());
        assertEquals(List.of("ed-a", "ed-b", "ed-c"),
                response.getEditors().stream().map(PayrollPeriodLockResponse.EditorSummary::getUserId).toList());
        assertEquals(1, response.getEditors().get(0).getBonusRank());
        assertNull(response.getEditors().get(1).getBonusRank());
        assertEquals(new BigDecimal("150"), response.getEditors().get(0).getBaseVnd());
    }

    @Test
    void lock_legacyPeriod_rowsKeepItsMonth() {
        period.setLegacyMonth(9);
        period.setLegacyYear(2026);
        rows(row("t1", "ed-a", "100", null));
        when(bonusTierRepository.findByProfileIdOrderByRankAsc(PROFILE)).thenReturn(List.of(
                BonusTier.builder().profileId(PROFILE).rank(1).enabled(true).percent(BigDecimal.TEN).build()));

        service.lock(CALLER, WS, PERIOD);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<MonthlyBonus>> bonuses = ArgumentCaptor.forClass(List.class);
        verify(monthlyBonusRepository).saveAll(bonuses.capture());
        assertEquals(9, bonuses.getValue().get(0).getMonth());
        assertEquals(2026, bonuses.getValue().get(0).getYear());
    }

    @Test
    void lock_lockedOrClosed_is1197_andWritesNothing() {
        for (PayrollPeriodStatus status : List.of(PayrollPeriodStatus.LOCKED, PayrollPeriodStatus.CLOSED)) {
            period.setStatus(status);
            assertCode(ErrorCode.PAYROLL_CYCLE_LOCKED, () -> service.lock(CALLER, WS, PERIOD));
        }
        assertNothingWritten();
    }

    @Test
    void lock_paidRowInThePeriod_is1357() {
        when(payrollRepository.existsByWorkspaceIdAndPayrollPeriodIdAndStatus(WS, PERIOD, Payroll.STATUS_PAID)).thenReturn(true);
        assertCode(ErrorCode.PAYROLL_HAS_PAYMENTS, () -> service.lock(CALLER, WS, PERIOD));
        assertNothingWritten();
    }

    @Test
    void lock_noCompletedTask_is1199() {
        rows();
        assertCode(ErrorCode.PAYROLL_NO_COMPLETED_TASKS, () -> service.lock(CALLER, WS, PERIOD));
        assertNothingWritten();
    }

    /** Round D (review finding): a period holding only adjustments is locked with an empty task snapshot — no rank, no bonus. */
    @Test
    void lock_onlyAdjustments_locksWithAnEmptySnapshot_noRankNoBonus() {
        rows();
        when(payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(WS, PERIOD,
                xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.ADJUSTMENT)).thenReturn(List.of(
                xyz.hustlytasker.payroll.entity.PayrollPeriodItem.builder().id("adj").payrollPeriodId(PERIOD).workspaceId(WS)
                        .kind(xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.ADJUSTMENT).assigneeId("ed-a")
                        .valueVnd(new BigDecimal("150000")).reason("make-up").build()));

        var response = service.lock(CALLER, WS, PERIOD);

        assertEquals(0, response.getSnapshotTaskCount());
        assertTrue(response.getEditors().isEmpty());
        assertTrue(response.getBonuses().isEmpty());
        verify(payrollPeriodItemRepository, never()).findTaskIdsHoldingTaskItem(anyCollection());
        verify(payrollPeriodRepository).casLock(eq(PERIOD), any(), eq(CALLER), eq(3));
    }

    @Test
    void lock_aTaskAlreadyInAnotherSnapshot_isRefused_notA500() {
        rows(row("t1", "ed-a", "100", null), row("t2", "ed-b", "100", null));
        when(payrollPeriodItemRepository.findTaskIdsHoldingTaskItem(anyCollection())).thenReturn(List.of("t2"));
        assertCode(ErrorCode.TASK_ASSIGNEE_ALREADY_PAID, () -> service.lock(CALLER, WS, PERIOD));
        assertNothingWritten();
    }

    @Test
    void lock_casLostDespiteTheLock_isRaceLost() {
        rows(row("t1", "ed-a", "100", null));
        when(payrollPeriodRepository.casLock(eq(PERIOD), any(), eq(CALLER), eq(3))).thenReturn(0);
        assertCode(ErrorCode.PAYROLL_CALCULATION_RACE_LOST, () -> service.lock(CALLER, WS, PERIOD));
    }

    @Test
    void lock_auditFailure_doesNotUndoTheLock() {
        rows(row("t1", "ed-a", "100", null));
        doThrow(new IllegalStateException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertEquals(1, service.lock(CALLER, WS, PERIOD).getSnapshotTaskCount());
    }

    @Test
    void lock_guardRefusal_stopsBeforeTheLock() {
        when(accessGuard.requireWriter(CALLER, WS)).thenThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        assertCode(ErrorCode.WORKSPACE_ACCESS_DENIED, () -> service.lock(CALLER, WS, PERIOD));
        verify(accessGuard, never()).lockPeriod(anyString());
    }

    // ---- Unlock -------------------------------------------------------------------------------------------------

    @Test
    void unlock_deletesTheTaskSnapshotBonusesRanks_thenOpens_auditBare() {
        period.setStatus(PayrollPeriodStatus.LOCKED);

        service.unlock(CALLER, WS, PERIOD);

        InOrder order = inOrder(accessGuard, payrollPeriodItemRepository, monthlyBonusRepository, monthlyRankRepository,
                payrollPeriodRepository, auditLogService);
        order.verify(accessGuard).lockPeriod(PERIOD);
        order.verify(accessGuard).loadPeriod(WS, PERIOD);
        order.verify(payrollPeriodItemRepository).deleteByWorkspaceIdAndPayrollPeriodIdAndKind(WS, PERIOD, PayrollPeriodItemKind.TASK);
        order.verify(monthlyBonusRepository).deleteByWorkspaceIdAndPayrollPeriodId(WS, PERIOD);
        order.verify(monthlyRankRepository).deleteByWorkspaceIdAndPayrollPeriodId(WS, PERIOD);
        order.verify(payrollPeriodRepository).casUnlock(eq(PERIOD), any(), eq(3));
        order.verify(auditLogService).record(WS, PROFILE, CALLER, "payroll.bonus_reverted", "PayrollPeriod", PERIOD);
        verify(payrollPeriodItemRepository, never())
                .deleteByWorkspaceIdAndPayrollPeriodIdAndKind(WS, PERIOD, PayrollPeriodItemKind.ADJUSTMENT);
    }

    @Test
    void unlock_auditFailure_propagates_soTheTransactionRollsBack() {
        period.setStatus(PayrollPeriodStatus.LOCKED);
        doThrow(new IllegalStateException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertThrows(IllegalStateException.class, () -> service.unlock(CALLER, WS, PERIOD));
    }

    @Test
    void unlock_refusals() {
        period.setStatus(PayrollPeriodStatus.OPEN);
        assertCode(ErrorCode.PAYROLL_CYCLE_NOT_LOCKED, () -> service.unlock(CALLER, WS, PERIOD));
        period.setStatus(PayrollPeriodStatus.CLOSED);
        assertCode(ErrorCode.PAYROLL_CYCLE_LOCKED, () -> service.unlock(CALLER, WS, PERIOD));

        period.setStatus(PayrollPeriodStatus.LOCKED);
        when(payrollRepository.existsByWorkspaceIdAndPayrollPeriodIdAndStatus(WS, PERIOD, Payroll.STATUS_PAID)).thenReturn(true);
        assertCode(ErrorCode.PAYROLL_HAS_PAYMENTS, () -> service.unlock(CALLER, WS, PERIOD));

        when(payrollRepository.existsByWorkspaceIdAndPayrollPeriodIdAndStatus(WS, PERIOD, Payroll.STATUS_PAID)).thenReturn(false);
        when(payrollPeriodItemRepository.existsAdjustmentAgainstPeriod(WS, PERIOD)).thenReturn(true);
        assertCode(ErrorCode.PAYROLL_HAS_PAYMENTS, () -> service.unlock(CALLER, WS, PERIOD));

        verify(payrollPeriodItemRepository, never()).deleteByWorkspaceIdAndPayrollPeriodIdAndKind(any(), any(), any());
        verify(payrollPeriodRepository, never()).casUnlock(any(), any(), anyInt());
    }

    /** Review fix (ka-final): if the source-item FK still refuses the snapshot's delete, the answer is 1357 — never a 500. */
    @Test
    void unlock_sourceItemForeignKeyRefusal_is1357_notA500() {
        period.setStatus(PayrollPeriodStatus.LOCKED);
        when(payrollPeriodItemRepository.deleteByWorkspaceIdAndPayrollPeriodIdAndKind(WS, PERIOD, PayrollPeriodItemKind.TASK))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("PayrollPeriodItem_sourceItemId_fkey"));

        assertCode(ErrorCode.PAYROLL_HAS_PAYMENTS, () -> service.unlock(CALLER, WS, PERIOD));
        verify(payrollPeriodRepository, never()).casUnlock(any(), any(), anyInt());
    }

    // ---------------------------------------------------------------------------------------------------------------

    private void assertNothingWritten() {
        verify(payrollPeriodItemRepository, never()).saveAll(anyList());
        verify(monthlyRankRepository, never()).saveAll(anyList());
        verify(monthlyBonusRepository, never()).saveAll(anyList());
        verify(payrollPeriodRepository, never()).casLock(any(), any(), any(), anyInt());
    }

    private static void assertCode(ErrorCode expected, org.junit.jupiter.api.function.Executable call) {
        AppException e = assertThrows(AppException.class, call);
        assertEquals(expected, e.getErrorCode());
    }
}
