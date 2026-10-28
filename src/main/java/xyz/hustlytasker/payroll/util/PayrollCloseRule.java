package xyz.hustlytasker.payroll.util;

import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Payroll period round A (plan §2.1, §4.5; review fix ka-final) — what Close does with each task of the period, in one place
 * for the Close itself, its 1605 count, the Salary page and the period list ({@code PayrollPeriodItemRepository.CLOSE_MOVES}):
 * <ul>
 *   <li><b>kept</b>: the tasks the period's snapshot holds (a TASK item of this period), and Completed tasks without an editor
 *       (nothing to pay; their billing month stays);</li>
 *   <li><b>moved</b> to the OPEN period the admin picks ("unfinished", 1605 without one): every other task that can still be
 *       paid — not Completed, or Completed with an editor but not in the snapshot (a legacy snapshot cut at the editor's
 *       payment by V82, an editor added after the Lock): it is paid in the next period instead of never;</li>
 *   <li><b>detached</b> (no period): cancelled tasks. Nothing is paid for them; a restored one shows in "Tasks without a
 *       period" and is given an open period there — no task is ever worked on inside a CLOSED period unpaid, and no old
 *       month needs an extra OPEN period just to hold its cancelled tasks.</li>
 * </ul>
 * Round E (owner Q1=B of 2026-10-13): a task's client invoice plays no part — an unfinished task on an invoice of this period
 * moves like any other; the invoice keeps the period it was issued for.
 */
public final class PayrollCloseRule {

    /** Cancelled, both spellings: detached at Close. */
    public static final Set<String> CANCELLED = TaskStatusCatalog.CANCELLED_ANY;
    /** The status the snapshot pays. */
    public static final Set<String> COMPLETED = TaskStatusCatalog.SALARY_COMPLETED;

    private PayrollCloseRule() {
    }

    /** How many tasks the period's Close would move (needs a target, else 1605). */
    public static long unfinishedCount(PayrollPeriodItemRepository items, String workspaceId, String periodId) {
        return items.countTasksCloseWouldMove(workspaceId, periodId, CANCELLED, COMPLETED, PayrollPeriodStatus.OPEN,
                PayrollPeriodItemKind.TASK);
    }

    /** {@link #unfinishedCount} of every period of the workspace that has any (one GROUP BY). */
    public static Map<String, Long> unfinishedCounts(PayrollPeriodItemRepository items, String workspaceId) {
        return items.countTasksCloseWouldMoveByPeriod(workspaceId, CANCELLED, COMPLETED, PayrollPeriodStatus.OPEN,
                        PayrollPeriodItemKind.TASK).stream()
                .collect(Collectors.toMap(PayrollPeriodItemRepository.PeriodTaskCount::getPayrollPeriodId,
                        c -> c.getTaskCount() != null ? c.getTaskCount() : 0L, Long::sum));
    }

    /** The ids the Close of the (LOCKED) period moves. */
    public static List<String> idsToMove(PayrollPeriodItemRepository items, String workspaceId, String periodId) {
        return items.findTaskIdsCloseWouldMove(workspaceId, periodId, CANCELLED, COMPLETED, PayrollPeriodStatus.OPEN,
                PayrollPeriodItemKind.TASK);
    }

    /** Relabels {@link #idsToMove}'s tasks to {@code toPeriodId}; returns how many. */
    public static int move(PayrollPeriodItemRepository items, String workspaceId, String fromPeriodId, String toPeriodId) {
        return items.moveTasksAtClose(workspaceId, fromPeriodId, toPeriodId, CANCELLED, COMPLETED, PayrollPeriodItemKind.TASK);
    }

    /** The cancelled tasks the Close lets go of. */
    public static List<String> idsToDetach(PayrollPeriodItemRepository items, String workspaceId, String periodId) {
        return items.findCancelledTaskIdsToDetach(workspaceId, periodId, CANCELLED, PayrollPeriodItemKind.TASK);
    }

    /** Detaches {@link #idsToDetach}'s tasks (no period); returns how many. */
    public static int detach(PayrollPeriodItemRepository items, String workspaceId, String periodId) {
        return items.detachCancelledTasksAtClose(workspaceId, periodId, CANCELLED, PayrollPeriodItemKind.TASK);
    }
}
