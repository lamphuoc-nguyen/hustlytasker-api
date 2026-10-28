package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.domain.PageImpl;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.util.PayrollPeriodLocks;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.PeriodRef;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.PeriodState;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.PeriodStatus;
import xyz.hustlytasker.task.repository.TaskRepository;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.4) — the task side of a task's period: the checks of a named period (1603/1604),
 * which status moves touch pay, the LOCKED-period guard (1197, CLOSED allowed — Q2=A) with its shared advisory lock taken
 * BEFORE the state is read, and the list's period names (one query per page).
 */
class TaskPayrollPeriodsTest {

    private static final String WS = "ws-1";

    private PayrollPeriodQuery query;
    private TaskRepository taskRepository;
    private TaskPayrollPeriods periods;

    @BeforeEach
    void setUp() {
        query = mock(PayrollPeriodQuery.class);
        taskRepository = mock(TaskRepository.class);
        periods = new TaskPayrollPeriods(query, taskRepository);
    }

    private void given(String id, PeriodStatus status) {
        when(query.stateOf(id, WS)).thenReturn(Optional.of(new PeriodState(id, "Name " + id, status)));
    }

    private static Task task(String status, String periodId) {
        return Task.builder().id("t-1").workspaceId(WS).status(status).payrollPeriodId(periodId).build();
    }

    @Test
    void theLockKeyIsPayrollsOwnKey() {
        assertEquals(PayrollPeriodLocks.key("p-9"), TaskPayrollPeriods.LOCK_KEY_PREFIX + "p-9",
                "task and payroll must lock the SAME advisory key, or a Lock and a task move interleave");
    }

    @Test
    void defaultForIsTheNewestOpenPeriodOrNone_heldThenReadAgain() {
        when(query.newestOpenPeriodId(WS)).thenReturn(Optional.of("p-open"));
        assertEquals("p-open", periods.defaultFor(WS));
        InOrder order = inOrder(query, taskRepository);
        order.verify(query).newestOpenPeriodId(WS);
        order.verify(taskRepository).holdPayrollPeriodLockShared("payroll:period:p-open");
        order.verify(query).newestOpenPeriodId(WS);

        when(query.newestOpenPeriodId("ws-2")).thenReturn(Optional.empty());
        assertNull(periods.defaultFor("ws-2"));
        verify(taskRepository, never()).holdPayrollPeriodLockShared("payroll:period:null");
    }

    @Test
    void defaultFor_aLockThatCommittedWhileWeWaited_givesTheNextOpenPeriod_orNoneWhenItKeepsChanging() {
        // p-new was being locked: after the hold the fresh read no longer finds it OPEN — p-older is held and confirmed.
        when(query.newestOpenPeriodId(WS)).thenReturn(Optional.of("p-new"), Optional.of("p-older"), Optional.of("p-older"));
        assertEquals("p-older", periods.defaultFor(WS));
        verify(taskRepository).holdPayrollPeriodLockShared("payroll:period:p-new");
        verify(taskRepository).holdPayrollPeriodLockShared("payroll:period:p-older");

        // The last OPEN one got locked meanwhile: none open now — a task without a period.
        when(query.newestOpenPeriodId("ws-3")).thenReturn(Optional.of("p-last"), Optional.empty());
        assertNull(periods.defaultFor("ws-3"));

        // Never settles (pathological): no unchecked period, the task is created without one.
        when(query.newestOpenPeriodId("ws-4")).thenReturn(Optional.of("a"), Optional.of("b"), Optional.of("c"),
                Optional.of("d"), Optional.of("e"));
        assertNull(periods.defaultFor("ws-4"));
    }

    @Test
    void requireOpen_unknownOrForeign1603_notOpen1604_open() {
        when(query.stateOf("ghost", WS)).thenReturn(Optional.empty());
        given("locked", PeriodStatus.LOCKED);
        given("closed", PeriodStatus.CLOSED);
        given("open", PeriodStatus.OPEN);

        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND,
                assertThrows(AppException.class, () -> periods.requireOpen("ghost", WS)).getErrorCode());
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN,
                assertThrows(AppException.class, () -> periods.requireOpen("locked", WS)).getErrorCode());
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN,
                assertThrows(AppException.class, () -> periods.requireOpen("closed", WS)).getErrorCode());
        assertEquals("open", periods.requireOpen("open", WS).id());

        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND.getMessage(), periods.openOrReason("ghost", WS));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN.getMessage(), periods.openOrReason("locked", WS));
        assertNull(periods.openOrReason("open", WS));
        // A batch's named period is held (shared) before it is read — the batch inserts into it in this transaction.
        InOrder order = inOrder(taskRepository, query);
        order.verify(taskRepository).holdPayrollPeriodLockShared("payroll:period:open");
        order.verify(query).stateOf("open", WS);
    }

    @Test
    void touchesPay_enteringOrLeavingCompletedOrCancelled() {
        assertTrue(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.COMPLETED), "complete");
        assertTrue(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.REVIEW_A6), "reopen");
        assertTrue(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED), "cancel a done one");
        assertTrue(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.CANCELLED), "cancel/delete/archive");
        assertTrue(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.CANCELLED, TaskStatusCatalog.ASSIGNED), "restore");
        assertTrue(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.CANCELLED_LEGACY, TaskStatusCatalog.WAITING_FOR_ASSIGN));

        assertFalse(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVIEW_A2));
        assertFalse(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.COMPLETED), "no move");
        assertFalse(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.CANCELLED_LEGACY, TaskStatusCatalog.CANCELLED), "spelling only");
        assertFalse(TaskPayrollPeriods.touchesPay(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.OVERDUE));

        assertFalse(TaskPayrollPeriods.guarded(task(TaskStatusCatalog.COMPLETED, null), TaskStatusCatalog.REVIEW_A6),
                "a task without a period has no snapshot to protect");
        assertTrue(TaskPayrollPeriods.guarded(task(TaskStatusCatalog.COMPLETED, "p"), TaskStatusCatalog.REVIEW_A6));
    }

    @Test
    void inALockedPeriod_aPayMoveIsRefused1197_afterTheSharedLockIsTaken() {
        given("p-locked", PeriodStatus.LOCKED);

        AppException ex = assertThrows(AppException.class, () -> periods.ensureStatusMoveAllowed(
                task(TaskStatusCatalog.REVIEW_A5, "p-locked"), TaskStatusCatalog.COMPLETED));

        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, ex.getErrorCode());
        InOrder order = inOrder(taskRepository, query);
        order.verify(taskRepository).holdPayrollPeriodLockShared("payroll:period:p-locked");
        order.verify(query).stateOf("p-locked", WS);
    }

    @Test
    void closedAndOpenPeriodsAllowEveryMove_andOtherMovesAskNothing() {
        given("p-closed", PeriodStatus.CLOSED);
        given("p-open", PeriodStatus.OPEN);

        assertDoesNotThrow(() -> periods.ensureStatusMoveAllowed(task(TaskStatusCatalog.COMPLETED, "p-closed"),
                TaskStatusCatalog.REVIEW_A6));
        assertDoesNotThrow(() -> periods.ensureStatusMoveAllowed(task(TaskStatusCatalog.REVIEW_A5, "p-open"),
                TaskStatusCatalog.COMPLETED));

        PayrollPeriodQuery untouched = mock(PayrollPeriodQuery.class);
        TaskRepository untouchedRepo = mock(TaskRepository.class);
        TaskPayrollPeriods fresh = new TaskPayrollPeriods(untouched, untouchedRepo);
        fresh.ensureStatusMoveAllowed(task(TaskStatusCatalog.IN_PROGRESS, "p-locked"), TaskStatusCatalog.REVIEW_A2);
        fresh.ensureStatusMoveAllowed(task(TaskStatusCatalog.REVIEW_A5, null), TaskStatusCatalog.COMPLETED);
        verifyNoInteractions(untouched, untouchedRepo);
    }

    // ---- round D -------------------------------------------------------------------------------------------------------

    private static Task task(String status, String periodId, String assigneeId) {
        return Task.builder().id("t-1").workspaceId(WS).status(status).payrollPeriodId(periodId).assigneeId(assigneeId).build();
    }

    @Test
    void roundD_closedPeriod_refusesCompletingAnEditorsTaskItsSnapshotDoesNotHold_1197() {
        given("p-closed", PeriodStatus.CLOSED);
        when(query.snapshotHolds("p-closed", "t-1")).thenReturn(false);

        AppException ex = assertThrows(AppException.class, () -> periods.ensureStatusMoveAllowed(
                task(TaskStatusCatalog.REVIEW_A5, "p-closed", "editor-1"), TaskStatusCatalog.COMPLETED));
        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, ex.getErrorCode());

        // Without an editor nothing is owed: allowed. Leaving Completed (reopen) is allowed too (a discrepancy).
        assertDoesNotThrow(() -> periods.ensureStatusMoveAllowed(task(TaskStatusCatalog.REVIEW_A5, "p-closed", null),
                TaskStatusCatalog.COMPLETED));
        assertDoesNotThrow(() -> periods.ensureStatusMoveAllowed(task(TaskStatusCatalog.COMPLETED, "p-closed", "editor-1"),
                TaskStatusCatalog.REVIEW_A6));

        // A snapshotted task completed again: its snapshot pays it.
        when(query.snapshotHolds("p-closed", "t-1")).thenReturn(true);
        assertDoesNotThrow(() -> periods.ensureStatusMoveAllowed(task(TaskStatusCatalog.REVIEW_A5, "p-closed", "editor-1"),
                TaskStatusCatalog.COMPLETED));
    }

    @Test
    void roundD_requireSourceReleasable_openYes_closedOnlyOutsideItsSnapshot_lockedNever_unknown1604() {
        given("p-open", PeriodStatus.OPEN);
        given("p-closed", PeriodStatus.CLOSED);
        given("p-locked", PeriodStatus.LOCKED);
        when(query.stateOf("ghost", WS)).thenReturn(Optional.empty());
        Task t = task(TaskStatusCatalog.COMPLETED, "p-closed", "editor-1");

        assertDoesNotThrow(() -> periods.requireSourceReleasable("p-open", t));
        when(query.snapshotHolds("p-closed", "t-1")).thenReturn(false);
        assertDoesNotThrow(() -> periods.requireSourceReleasable("p-closed", t));
        when(query.snapshotHolds("p-closed", "t-1")).thenReturn(true);
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN,
                assertThrows(AppException.class, () -> periods.requireSourceReleasable("p-closed", t)).getErrorCode());
        when(query.snapshotHolds("p-locked", "t-1")).thenReturn(false);
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN,
                assertThrows(AppException.class, () -> periods.requireSourceReleasable("p-locked", t)).getErrorCode());
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN,
                assertThrows(AppException.class, () -> periods.requireSourceReleasable("ghost", t)).getErrorCode());
    }

    @Test
    void holdForMove_takesBothPeriodsInIdOrder_andSkipsANullSource() {
        periods.holdForMove("p-b", "p-a");
        InOrder order = inOrder(taskRepository);
        order.verify(taskRepository).holdPayrollPeriodLockShared("payroll:period:p-a");
        order.verify(taskRepository).holdPayrollPeriodLockShared("payroll:period:p-b");

        TaskRepository other = mock(TaskRepository.class);
        new TaskPayrollPeriods(query, other).holdForMove(null, "p-x");
        verify(other).holdPayrollPeriodLockShared("payroll:period:p-x");
        verify(other, never()).holdPayrollPeriodLockShared("payroll:period:null");
    }

    @Test
    void withNames_oneQueryPerPage_noneWhenNoTaskHasAPeriod() {
        when(query.listPeriods(WS)).thenReturn(List.of(new PeriodRef("p-1", "October 2026", PeriodStatus.OPEN),
                new PeriodRef("p-2", "September 2026", PeriodStatus.LOCKED)));
        TaskListItemResponse a = TaskListItemResponse.builder().id("a").payrollPeriodId("p-1").build();
        TaskListItemResponse b = TaskListItemResponse.builder().id("b").payrollPeriodId("p-2").build();
        TaskListItemResponse c = TaskListItemResponse.builder().id("c").build();

        periods.withNames(WS, new PageImpl<>(List.of(a, b, c)));

        assertEquals("October 2026", a.getPayrollPeriodName());
        assertEquals("September 2026", b.getPayrollPeriodName());
        assertNull(c.getPayrollPeriodName());
        verify(query).listPeriods(WS);

        PayrollPeriodQuery quiet = mock(PayrollPeriodQuery.class);
        new TaskPayrollPeriods(quiet, taskRepository).withNames(WS, new PageImpl<>(List.of(
                TaskListItemResponse.builder().id("d").build())));
        verify(quiet, never()).listPeriods(anyString());
        verify(quiet, never()).stateOf(any(), any());
    }
}
