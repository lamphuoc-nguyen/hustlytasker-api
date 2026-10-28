package xyz.hustlytasker.task.rank;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.List;
import java.util.Optional;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.3) — the third port of {@code task.rank}, same pattern as
 * {@link PayrollCycleGateQuery} (and the former {@code MonthlyRankQuery}, removed in round A2): {@code task} asks about {@code PayrollPeriod} (owned by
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

    /**
     * Round D (review finding: a task completed inside a CLOSED period outside its snapshot was never paid) — does the period's
     * Lock snapshot hold this task (a TASK item of {@code periodId} for {@code taskId})? False for an unknown period or task.
     */
    boolean snapshotHolds(String periodId, String taskId);

    // ---- Round B (plan §4.6, §6): the period a REPORT covers — analytics, the leaderboard, production analytics, the MCP
    // report tools and the task export all resolve their optional `periodId` here, so they never disagree. ----

    /** The {@code periodId} a caller sends to ask a report for the whole workspace (every period, and tasks without one). */
    String ALL_PERIODS = "all";

    /**
     * The period a report covers. {@code periodId == null} ⇒ the whole workspace (every task, whatever its period).
     *
     * @param periodDefaulted true when the caller named no period and {@link #reportScope} chose it (or found none)
     */
    record ReportScope(String periodId, String periodName, PeriodStatus periodStatus, boolean periodDefaulted) {

        public boolean wholeWorkspace() {
            return periodId == null;
        }

        /** The status as the JSON text ({@code "OPEN"|"LOCKED"|"CLOSED"}), null for the whole workspace. */
        public String periodStatusName() {
            return periodStatus == null ? null : periodStatus.name();
        }
    }

    /**
     * Resolves the {@code periodId} a report was asked for:
     * <ul>
     *   <li>absent / blank ⇒ the default: the newest OPEN period; when none is open, the newest LOCKED/CLOSED one ("newest" as
     *       {@link #listPeriods}: greatest createdAt, then id); when the workspace has no period at all, the whole workspace
     *       (what every report showed before periods existed);</li>
     *   <li>{@value #ALL_PERIODS} (any case) ⇒ the whole workspace;</li>
     *   <li>any other value ⇒ that period, which must belong to {@code workspaceId}: an unknown id and another workspace's are
     *       the same 404 / 1603 {@code PAYROLL_PERIOD_NOT_FOUND}, so nothing leaks about other workspaces.</li>
     * </ul>
     * Call it AFTER the caller's access check: a caller without access gets the access error, never 1603.
     */
    default ReportScope reportScope(String workspaceId, String requestedPeriodId) {
        if (requestedPeriodId == null || requestedPeriodId.isBlank()) {
            List<PeriodRef> periods = listPeriods(workspaceId);
            return periods.stream().filter(p -> p.status() == PeriodStatus.OPEN).findFirst()
                    .or(() -> periods.stream().findFirst())
                    .map(p -> new ReportScope(p.id(), p.name(), p.status(), true))
                    .orElseGet(() -> new ReportScope(null, null, null, true));
        }
        String requested = requestedPeriodId.trim();
        if (ALL_PERIODS.equalsIgnoreCase(requested)) {
            return new ReportScope(null, null, null, false);
        }
        return stateOf(requested, workspaceId)
                .map(state -> new ReportScope(state.id(), state.name(), state.status(), false))
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
    }
}
