package xyz.hustlytasker.task.rank;

import java.util.List;
import java.util.Optional;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.3) — the third port of {@code task.rank}, same pattern as
 * {@link MonthlyRankQuery}/{@link PayrollCycleGateQuery}: {@code task} asks about {@code PayrollPeriod} (owned by
 * {@code payroll}) without depending on {@code payroll} — the edge {@code payroll -> task} exists, the reverse would close a
 * cycle ({@code ModulithTest}). Bean: {@code xyz.hustlytasker.payroll.rank.PayrollPeriodQueryAdapter}. Round B: {@code finance}
 * and {@code portal} read it too ({@code task::rank} added to their allowedDependencies then).
 *
 * <p>Reads without locks: a Lock/Close committing between this read and the caller's write is the same window the money gate
 * already has ({@code PayrollCycleGateQueryAdapter}); the caller's CAS on the task row is the concurrency fence.
 */
public interface PayrollPeriodQuery {

    /** Mirror of {@code payroll.entity.PayrollPeriodStatus} (task cannot see that enum). */
    enum PeriodStatus {
        OPEN,
        LOCKED,
        CLOSED;

        /** LOCKED or CLOSED: the period's pay is a snapshot; its tasks' money and period are frozen while LOCKED/CLOSED. */
        public boolean isLockedOrClosed() {
            return this != OPEN;
        }
    }

    /** What a caller needs to decide about one period: it exists in the asked workspace, its name, its status. */
    record PeriodState(String id, String name, PeriodStatus status) {

        public boolean isOpen() {
            return status == PeriodStatus.OPEN;
        }
    }

    /** One entry of a workspace's period list (task list "Period" column/filter, finance and portal pickers). */
    record PeriodRef(String id, String name, PeriodStatus status) {
    }

    /**
     * The workspace's newest OPEN period (greatest createdAt, then id) — the default {@code payrollPeriodId} of every new
     * task; empty when the workspace has no open period (the task is then created without one).
     */
    Optional<String> newestOpenPeriodId(String workspaceId);

    /** The period if it belongs to {@code workspaceId}; empty for an unknown id AND for another workspace's (1603). */
    Optional<PeriodState> stateOf(String periodId, String workspaceId);

    /** Every period of the workspace, newest first. */
    List<PeriodRef> listPeriods(String workspaceId);
}
