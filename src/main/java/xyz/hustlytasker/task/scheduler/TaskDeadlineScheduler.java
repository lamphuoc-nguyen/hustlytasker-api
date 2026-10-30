package xyz.hustlytasker.task.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskDeadlineSweepRepository;
import xyz.hustlytasker.task.repository.TaskDeadlineSweepRepository.Kind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.function.BooleanSupplier;

/**
 * Spec v2 §9.6 (W2) — hạn chót và Quá hạn: D1/E2, D2, nhắc 24h/1h. Every rule is gated by the workspace switch C3 ("Mark
 * overdue and remind before deadline", default OFF since V70 — owner decision 2026-10-04), read in SQL with the missing-row
 * default (TaskDeadlineSweepRepository).
 *
 * <h2>Two jobs, two cadences</h2>
 * <ul>
 *   <li><b>{@link #checkOverdueTasks} — hourly</b> (§9.6 "Cron chạy mỗi giờ"):
 *     <ul>
 *       <li><b>D1/E2</b>: Nhận task / Đã nhận task / Đang thực hiện with an editor ({@code OVERDUE_ELIGIBLE}) whose due instant
 *           passed → Quá hạn, version-checked CAS + one history row (CRON_DEADLINE, C3) in the same transaction; a lost
 *           CAS is a skip row (R7). Editor + manager(s) are told once per (task, deadline).</li>
 *       <li><b>C3 off</b>: no move, no notice — one SWITCH_OFF skip row per (task, deadline), so "why is it not Quá hạn?" has
 *           an answer (§14). A review-group task past its deadline gets the same "passed while C3 was off" mark, without a
 *           row (D2 moves nothing).</li>
 *       <li><b>D2</b>: Revision / A2–A7 past their due instant: the status is NEVER written (it would erase where the review
 *           round is); the {@code overdue} flag is computed on read (TaskDeadlines) and the manager (+ the editor at A3/A6/
 *           Revision) is told once per (task, deadline) — not at all when D1 already announced that same deadline (§11:
 *           one notice per event; a Quá hạn task moved into review keeps its flag). Pay follows status, so it is
 *           untouched (R10).</li>
 *     </ul></li>
 *   <li><b>{@link #sendDeadlineReminders} — every 5 minutes</b>: the late reminder's window is (due − 1h, due]. An hourly run
 *       would hit it exactly once only if it never slipped, and could land a minute before the deadline; every 5 minutes it
 *       lands 55–60 min before due (23h55–24h for the early one) and survives a missed run or a restart shorter than the
 *       window. Running more often costs one indexed query, and a re-run sends nothing: each milestone is claimed once per
 *       (task, editor, deadline).</li>
 * </ul>
 *
 * <h2>C3 back on: from then on, never backwards (§7.1)</h2>
 * "Hiệu lực từ lúc lưu trở đi. Không áp ngược": a deadline that passed while C3 was off (its C3 mark) is never flipped nor
 * announced after C3 comes back — the history would otherwise read "skipped: switch off" and then "changed by C3" for the
 * same event. A NEW deadline value is a new event and is handled normally. The read-side {@code overdue} flag still shows
 * such a task as late (it is), without a database read per response. "Passed while C3 was off" is known two ways: the C3
 * mark of an off-pass, and (V75) a due instant before C3 was last switched on ({@code "markOverdueAndRemindSince"}) — so
 * turning C3 on before the next :00 off-pass (right after V70 switched it off everywhere, or between two runs) acts on no
 * old deadline either: the next run's off-pass records the skip, D1/D2 leave it alone.
 *
 * <h2>What is swept</h2>
 * Live tasks of ACTIVE workspaces only (a trashed or suspended workspace refuses every manual write, so it gets neither
 * moves nor notices), and never a task carried into a newer month by a rollover: the copy carries the work, its deadline
 * and its marks, and the source left behind in the old month would repeat every reminder and notice (§11, R8).
 *
 * <h2>Once, and re-armed by a new deadline (R8)</h2>
 * Every notice is claimed first in {@code "TaskDeadlineMark"} (INSERT ... ON CONFLICT DO NOTHING) — never "does a
 * Notification exist?", which the user can hard-delete. The key carries the deadline value, so setting a new deadline arms
 * the reminders and the overdue notices again; the old forever-dedup on (user, task, type) is gone. Both jobs also run
 * under {@link ScheduledJobLock} (one instance per run); the claims are what make them correct, the lock only saves work.
 *
 * <h2>Back to production with a past deadline (§9.6, AC26)</h2>
 * A task restored from Đã huỷ (→ Nhận task), moved back by a manager (A2 → Đang thực hiện, Quá hạn → Đang thực hiện) or
 * copied by a rollover keeps its deadline (R3'). If that deadline has passed, the next hourly run moves it to Quá hạn —
 * the FE prompts for a new deadline first ({@code deadlinePassed} on the task response). The D1 notice is NOT repeated for
 * a deadline it was already sent for (manager moved it back on purpose); a new deadline is a new event. A rollover copy
 * inherits its source's marks (so the new month does not repeat a notice already sent), and the source is no longer
 * swept (so nothing later is sent twice).
 *
 * <p><b>Time zone.</b> Since V108 a deadline is a moment, stored as UTC (an all-day one as the end of its day in the zone
 * it was set in); "now" is UTC ({@link TaskDeadlines#now}), whatever the server's zone. A London all-day deadline is due
 * at 23:59:59 London time, a Vietnam one at 23:59:59 Vietnam time — each compared with the same UTC now.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskDeadlineScheduler {

    /** ScheduledJobLock names (one instance per run). */
    public static final String LOCK_OVERDUE_SWEEP = "task.deadline-overdue";
    public static final String LOCK_REMINDER_SWEEP = "task.deadline-reminders";

    /** History reasons (§14 "Lý do"): D1 from Đang thực hiện, E2 from Nhận task / Đã nhận task (never started). */
    static final String REASON_D1 = "deadlinePassed";
    static final String REASON_E2 = "deadlinePassedBeforeStart";

    private final TaskRepository taskRepository;
    private final TaskDeadlineSweepRepository sweepRepository;
    private final TaskStatusRecorder taskStatusRecorder;
    private final TaskDeadlineNotifier notifier;
    private final PlatformTransactionManager transactionManager;
    private final ScheduledJobLock scheduledJobLock;
    private final Clock clock;

    /** The early reminder's lead (§9.6: 24h). Kept configurable as before — see application.yml. */
    @Value("${app.notification.deadline-approaching-hours:24}")
    private int deadlineApproachingHours = 24;

    @Scheduled(cron = "0 0 * * * ?")
    public void checkOverdueTasks() {
        scheduledJobLock.runExclusive(LOCK_OVERDUE_SWEEP, () -> sweepOverdue(TaskDeadlines.now(clock)));
    }

    @Scheduled(cron = "0 */5 * * * ?")
    public void sendDeadlineReminders() {
        scheduledJobLock.runExclusive(LOCK_REMINDER_SWEEP, () -> sweepReminders(TaskDeadlines.now(clock)));
    }

    /**
     * One overdue pass as of {@code now} (UTC wall time, {@link TaskDeadlines#now} — the deadlines' frame since V108) — D1/E2, the C3-off skips, the
     * C3-off review marks, then D2. Public so tests can pin "now".
     */
    public void sweepOverdue(LocalDateTime now) {
        log.info("[CRON deadline] overdue sweep at {}", now);
        int moved = 0;
        for (Task task : sweepRepository.findProductionPastDeadline(TaskStatusCatalog.OVERDUE_ELIGIBLE, now, true)) {
            if (isolated(task, "D1", () -> markOverdue(task, now))) {
                moved++;
            }
        }
        int switchedOff = 0;
        for (Task task : sweepRepository.findProductionPastDeadline(TaskStatusCatalog.OVERDUE_ELIGIBLE, now, false)) {
            if (isolated(task, "C3 off", () -> recordSwitchedOff(task, now))) {
                switchedOff++;
            }
        }
        for (Task task : sweepRepository.findReviewPastDeadline(TaskStatusCatalog.REVIEW_GROUP, now, false)) {
            if (isolated(task, "C3 off (review)", () -> markReviewSwitchedOff(task, now))) {
                switchedOff++;
            }
        }
        int flagged = 0;
        for (Task task : sweepRepository.findReviewPastDeadline(TaskStatusCatalog.REVIEW_GROUP, now, true)) {
            if (isolated(task, "D2", () -> flagReviewOverdue(task, now))) {
                flagged++;
            }
        }
        log.info("[CRON deadline] overdue sweep done: {} moved to Quá hạn, {} skipped (C3 off), {} review tasks flagged",
                moved, switchedOff, flagged);
    }

    /** One reminder pass as of {@code now}. Public so tests can pin "now". */
    public void sweepReminders(LocalDateTime now) {
        Duration early = Duration.ofHours(deadlineApproachingHours);
        // V108: the column is the due moment (UTC), so the windows are exact; TaskDeadlines re-checks each row. LATE first:
        // it is the one that cannot wait.
        int sent = remind(TaskDeadlines.Reminder.LATE, Kind.REMIND_1H, now,
                now, now.plus(TaskDeadlines.LATE_REMINDER), early);
        sent += remind(TaskDeadlines.Reminder.EARLY, Kind.REMIND_24H, now,
                now.plus(TaskDeadlines.LATE_REMINDER), now.plus(early), early);
        if (sent > 0) {
            log.info("[CRON deadline] {} deadline reminder(s) sent", sent);
        }
    }

    private int remind(TaskDeadlines.Reminder reminder, Kind kind, LocalDateTime now, LocalDateTime from,
                       LocalDateTime to, Duration early) {
        int sent = 0;
        for (Task task : sweepRepository.findReminderCandidates(TaskStatusCatalog.OVERDUE_ELIGIBLE, from, to, kind)) {
            if (TaskDeadlines.reminderDue(task.getDeadline(), now, early) != reminder) {
                continue;
            }
            if (isolated(task, kind.name(), () -> {
                if (!sweepRepository.claimIfStill(task.getId(), kind, task.getDeadline(), task.getAssigneeId(),
                        TaskStatusCatalog.OVERDUE_ELIGIBLE)) {
                    return false;
                }
                notifier.reminder(task, reminder);
                return true;
            })) {
                sent++;
            }
        }
        return sent;
    }

    /**
     * D1/E2 for one task. The CAS, its history row and the notice claim commit together (one transaction per task, so a
     * bad row does not roll back the sweep); the notices go out after the commit.
     */
    private boolean markOverdue(Task task, LocalDateTime now) {
        if (!TaskDeadlines.deadlinePassed(task.getDeadline(), now)
                || !TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(task.getStatus())) {
            return false; // e.g. moved on, or the deadline changed since the finder read it
        }
        String from = task.getStatus();
        TaskStatusChange change = overdueChange(task);
        Boolean notify = new TransactionTemplate(transactionManager).execute(tx -> {
            int rows = taskRepository.casUpdateStatus(
                    task.getId(),
                    TaskStatusCatalog.OVERDUE,
                    task.getDeadline(), // R3': Quá hạn keeps the deadline
                    Boolean.TRUE.equals(task.getIsArchived()),
                    task.getProductLink(), // unchanged — the cron never touches submitted work
                    task.getVersion());
            if (rows == 0) {
                // R7: someone changed the task between the read and the write — skip quietly, with a trace.
                taskStatusRecorder.skipped(change, TaskStatusHistory.SkipReason.LOST_OPTIMISTIC_LOCK);
                return null;
            }
            taskStatusRecorder.changed(change);
            return sweepRepository.claim(task.getId(), Kind.OVERDUE_D1, task.getDeadline(),
                    TaskDeadlineSweepRepository.TASK_LEVEL);
        });
        if (notify == null) {
            return false;
        }
        log.info("[CRON deadline] task {} {} -> {}", task.getId(), from, TaskStatusCatalog.OVERDUE);
        if (notify) {
            notifier.productionOverdue(task, from);
        }
        return true;
    }

    /** C3 off: the skip row, once per (task, deadline) — the mark and the row commit together. */
    private boolean recordSwitchedOff(Task task, LocalDateTime now) {
        if (!TaskDeadlines.deadlinePassed(task.getDeadline(), now)) {
            return false;
        }
        TaskStatusChange change = overdueChange(task);
        return Boolean.TRUE.equals(new TransactionTemplate(transactionManager).execute(tx -> {
            if (!sweepRepository.claim(task.getId(), Kind.C3_OFF, task.getDeadline(), TaskDeadlineSweepRepository.TASK_LEVEL)) {
                return false;
            }
            taskStatusRecorder.skipped(change, TaskStatusHistory.SkipReason.SWITCH_OFF);
            return true;
        }));
    }

    /**
     * C3 off, review group: D2 would only have told someone, so there is no history row — only the mark that keeps this
     * deadline from being announced once C3 is back on (§7.1, no retroactive effect).
     */
    private boolean markReviewSwitchedOff(Task task, LocalDateTime now) {
        if (!TaskDeadlines.deadlinePassed(task.getDeadline(), now)) {
            return false;
        }
        return sweepRepository.claim(task.getId(), Kind.C3_OFF_REVIEW, task.getDeadline(),
                TaskDeadlineSweepRepository.TASK_LEVEL);
    }

    /** D2 for one task: no status write at all — claim, then tell. */
    private boolean flagReviewOverdue(Task task, LocalDateTime now) {
        if (!TaskDeadlines.deadlinePassed(task.getDeadline(), now)) {
            return false;
        }
        if (!sweepRepository.claimIfStill(task.getId(), Kind.OVERDUE_D2, task.getDeadline(),
                TaskDeadlineSweepRepository.TASK_LEVEL, TaskStatusCatalog.REVIEW_GROUP)) {
            return false;
        }
        notifier.reviewOverdue(task);
        return true;
    }

    private static TaskStatusChange overdueChange(Task task) {
        return TaskStatusChange.builder()
                .taskId(task.getId())
                .from(task.getStatus())
                .to(TaskStatusCatalog.OVERDUE)
                .trigger(TaskStatusHistory.Trigger.CRON_DEADLINE)
                .switchCode(TaskStatusHistory.SwitchCode.C3)
                .actorType(TaskStatusHistory.ActorType.SYSTEM)
                .reason(TaskStatusCatalog.IN_PROGRESS.equals(task.getStatus()) ? REASON_D1 : REASON_E2)
                // R8: one deadline passing is one event, however often the sweep re-runs.
                .eventKey("deadline:" + task.getDeadline())
                .build();
    }

    /** A failure on one task is logged and the sweep goes on (§15). */
    private static boolean isolated(Task task, String rule, BooleanSupplier step) {
        try {
            return step.getAsBoolean();
        } catch (RuntimeException e) {
            log.error("[CRON deadline] {} failed for task {}", rule, task.getId(), e);
            return false;
        }
    }
}
