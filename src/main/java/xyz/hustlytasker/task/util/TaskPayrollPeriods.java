package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.repository.TaskRepository;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.4) — the task side of a task's {@code payrollPeriodId}, in one place for every
 * module that writes a task: the default of a new task, the checks of a period a request names, the LOCKED-period guard on
 * status moves, and the period names of a task list. Asks {@code payroll} only through the {@link PayrollPeriodQuery} port
 * ({@code task} never depends on {@code payroll}; ModulithTest). In {@code task::util}, so the review module's status moves
 * (TaskSyncServiceImpl) apply the same guard as the task module's.
 *
 * <p><b>Concurrency.</b> Lock ("Calculate bonuses"), Unlock and Close take {@code pg_advisory_xact_lock} on
 * {@code "payroll:period:" + id} ({@code PayrollPeriodLocks.key}, payroll module). A task write that changes what a snapshot
 * would hold — moving a task between periods, or a status move into or out of Completed / cancelled — takes the SAME key in
 * shared mode ({@code pg_advisory_xact_lock_shared}) before it reads the period's state, and before its own row write: task
 * writes never wait on each other, but a Lock either sees the move committed or makes the move wait and then read LOCKED.
 * Without it a Completed task could slip into a period between its snapshot and its LOCKED stamp, unpaid, or leave it after.
 */
@Component
@RequiredArgsConstructor
public class TaskPayrollPeriods {

    /**
     * The advisory-lock namespace of a period — must stay EQUAL to {@code payroll.util.PayrollPeriodLocks.key} (task cannot
     * import payroll; {@code TaskPayrollPeriodsTest} pins the two together).
     */
    public static final String LOCK_KEY_PREFIX = "payroll:period:";

    /** What a payroll snapshot depends on: Completed (paid) and cancelled (both spellings — archived goes with it). */
    private static final Set<String> PAY_RELEVANT = Set.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED,
            TaskStatusCatalog.CANCELLED_LEGACY);

    private final PayrollPeriodQuery payrollPeriodQuery;
    private final TaskRepository taskRepository;

    /** How many times {@link #defaultFor} re-reads when the newest OPEN period changed under it (a Lock or a new period). */
    static final int DEFAULT_ATTEMPTS = 3;

    /**
     * The workspace's newest OPEN period — the period of a new task that names none; null = none open (task without one).
     * Held (shared) and read again before it is returned: a Lock committing between the read and the task's INSERT would
     * otherwise get a task in a period it already stamped LOCKED (it waits for the shared hold instead). The second read is a
     * fresh query on the status (not a cached entity), so it sees a Lock that committed while we waited. When the answer
     * keeps changing, the task is created without a period ("Tasks without a period") rather than in an unchecked one.
     */
    public String defaultFor(String workspaceId) {
        String candidate = payrollPeriodQuery.newestOpenPeriodId(workspaceId).orElse(null);
        for (int attempt = 0; candidate != null && attempt < DEFAULT_ATTEMPTS; attempt++) {
            taskRepository.holdPayrollPeriodLockShared(LOCK_KEY_PREFIX + candidate);
            String now = payrollPeriodQuery.newestOpenPeriodId(workspaceId).orElse(null);
            if (candidate.equals(now)) {
                return candidate;
            }
            candidate = now;
        }
        return null;
    }

    /**
     * A period a request names for one of {@code workspaceId}'s tasks: it must be in that workspace (else 1603, the same for
     * an unknown id and another workspace's) and OPEN (else 1604).
     */
    public PayrollPeriodQuery.PeriodState requireOpen(String periodId, String workspaceId) {
        PayrollPeriodQuery.PeriodState state = payrollPeriodQuery.stateOf(periodId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
        if (!state.isOpen()) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        }
        return state;
    }

    /**
     * {@link #requireOpen} as a batch row's verdict: null when fine, else the message of 1603/1604 (the batch's markers). The
     * period is held (shared) first, like {@link #defaultFor}: the batch's tasks are inserted into it in this transaction.
     */
    public String openOrReason(String periodId, String workspaceId) {
        taskRepository.holdPayrollPeriodLockShared(LOCK_KEY_PREFIX + periodId);
        java.util.Optional<PayrollPeriodQuery.PeriodState> state = payrollPeriodQuery.stateOf(periodId, workspaceId);
        if (state.isEmpty()) {
            return ErrorCode.PAYROLL_PERIOD_NOT_FOUND.getMessage();
        }
        return state.get().isOpen() ? null : ErrorCode.PAYROLL_PERIOD_NOT_OPEN.getMessage();
    }

    /**
     * Before moving a task from one period to another: hold both periods (shared, in id order so two moves never wait on each
     * other crosswise). The caller then reads their states and writes the task in the same transaction.
     */
    public void holdForMove(String fromPeriodId, String toPeriodId) {
        TreeSet<String> ids = new TreeSet<>();
        if (fromPeriodId != null) {
            ids.add(fromPeriodId);
        }
        if (toPeriodId != null) {
            ids.add(toPeriodId);
        }
        ids.forEach(id -> taskRepository.holdPayrollPeriodLockShared(LOCK_KEY_PREFIX + id));
    }

    /**
     * Does a move {@code from → to} change what a period's pay snapshot holds? It enters or leaves Completed, cancels, or
     * restores a cancelled task (reopen, restore, delete and archive are among these). Moves between other statuses do not.
     */
    public static boolean touchesPay(String from, String to) {
        if (to == null || Objects.equals(from, to)) {
            return false;
        }
        boolean fromCancelled = TaskStatusCatalog.CANCELLED_ANY.contains(from);
        boolean toCancelled = TaskStatusCatalog.CANCELLED_ANY.contains(to);
        if (fromCancelled && toCancelled) {
            return false; // the legacy spelling to the new one: still cancelled
        }
        return PAY_RELEVANT.contains(from) || PAY_RELEVANT.contains(to);
    }

    /**
     * Whether {@link #ensureStatusMoveAllowed} has anything to ask — a task with a period and a move that {@link #touchesPay}.
     * Static, so callers (and unit tests that build services without this bean) ask nothing for the other moves.
     */
    public static boolean guarded(Task task, String toStatus) {
        return task != null && task.getPayrollPeriodId() != null && touchesPay(task.getStatus(), toStatus);
    }

    /**
     * Plan §4.4 / §6 — inside a LOCKED period a task may not enter or leave Completed, be cancelled (deleted, archived), be
     * reopened or restored: its bonuses were computed on the snapshot (1197). A CLOSED period allows it (Q2=A: the change shows
     * as a discrepancy); an OPEN one has no snapshot yet. Holds the period (shared) first — see the class javadoc.
     */
    public void ensureStatusMoveAllowed(Task task, String toStatus) {
        if (!guarded(task, toStatus)) {
            return;
        }
        taskRepository.holdPayrollPeriodLockShared(LOCK_KEY_PREFIX + task.getPayrollPeriodId());
        payrollPeriodQuery.stateOf(task.getPayrollPeriodId(), task.getWorkspaceId())
                .filter(state -> state.status() == PayrollPeriodQuery.PeriodStatus.LOCKED)
                .ifPresent(state -> {
                    throw new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED);
                });
    }

    /** id → name of every period of the workspace — one query, for a page of tasks. */
    public Map<String, String> namesOf(String workspaceId) {
        return payrollPeriodQuery.listPeriods(workspaceId).stream()
                .collect(Collectors.toMap(PayrollPeriodQuery.PeriodRef::id, PayrollPeriodQuery.PeriodRef::name, (a, b) -> a));
    }

    /** A page of one workspace's tasks gets each task's period name (one query per page, none when no task has a period). */
    public Page<TaskListItemResponse> withNames(String workspaceId, Page<TaskListItemResponse> page) {
        if (page == null || page.isEmpty() || page.stream().allMatch(r -> r.getPayrollPeriodId() == null)) {
            return page;
        }
        Map<String, String> names = namesOf(workspaceId);
        page.forEach(r -> r.setPayrollPeriodName(r.getPayrollPeriodId() == null ? null : names.get(r.getPayrollPeriodId())));
        return page;
    }
}
