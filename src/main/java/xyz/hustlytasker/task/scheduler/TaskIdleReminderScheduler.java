package xyz.hustlytasker.task.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Candidate;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Claimed;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

/**
 * Spec v2 §7.3 switch T5 "Remind when a task sits still" (W5-B; T5a-T5i, §11 last row, AC43-AC46) — off by default for
 * every workspace (V70). When an agency turns it on, the person a task is waiting for is reminded once it has sat in a
 * waiting status for N days: the manager for A2/A4/A7 and A5 (to chase the client — or, once the client answered, to act
 * on it), the editor for A3/A6. Who and how many days per sub-item: {@link TaskIdleReminderRepository}; the words:
 * {@link TaskIdleReminderNotifier}.
 *
 * <h2>Every 15 minutes</h2>
 * Thresholds are whole days, so a reminder up to 15 minutes after the threshold is on time for anyone, and a missed run
 * (restart, deploy) is caught by the next one; the scan is one query, cheap while few workspaces have T5 on. Minute
 * 2/17/32/47 keeps it off the :00 deadline sweeps. A run handles at most {@link #BATCH} reminders, longest-waiting first
 * (an agency turning T5 on with a backlog); the rest go out on the following runs.
 *
 * <h2>Once per entry, never after the switch is off (T5f, T5h, R8, R12)</h2>
 * The scan only proposes; each reminder is CLAIMED by one conditional UPDATE that re-reads the task and the settings as they
 * are at that moment (same entry, still due, T5 and the sub-item still on with the current day count, workspace ACTIVE,
 * not archived) and stamps the entry. Only a claim that landed is sent, after its commit — a re-run, a second instance, a
 * task that moved or a switch turned off in between all send nothing. Leaving the status and coming back is a new entry
 * ({@code "statusChangedAt"}, V72 trigger), and so is a client's answer at A5 ({@code "clientAnsweredAt"}, V74): the count
 * restarts. The job runs under {@link ScheduledJobLock} too (one instance per run); the claim is what makes it correct,
 * the lock only saves work.
 *
 * <h2>A reminder only (T5g)</h2>
 * The claim writes the dedupe stamp and nothing else: never the status, the deadline, the version (a reminder must not make
 * someone's save fail with "changed by someone else") or {@code updatedAt} (V72). No status-history row: nothing changed
 * and nothing was skipped. Pay follows status, so it is untouched.
 *
 * <p><b>Clock.</b> {@code "statusChangedAt"} is the database session's local time, which is the JVM's zone (the connection
 * sets it so), so "now" is read in that zone ({@link #now(Clock)}) — not in Vietnam time like the deadlines, which are typed
 * by people. Texts show Vietnam time.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskIdleReminderScheduler {

    /** ScheduledJobLock name (one instance per run). */
    public static final String LOCK_IDLE_SWEEP = "task.idle-reminders";

    /** Reminders claimed per run at most — see class javadoc. */
    static final int BATCH = 500;

    private final TaskIdleReminderRepository repository;
    private final TaskIdleReminderNotifier notifier;
    private final PlatformTransactionManager transactionManager;
    private final ScheduledJobLock scheduledJobLock;
    private final Clock clock;

    @Scheduled(cron = "0 2/15 * * * ?")
    public void remindIdleTasks() {
        scheduledJobLock.runExclusive(LOCK_IDLE_SWEEP, () -> sweep(now(clock)));
    }

    /** "Now" in the frame of {@code "statusChangedAt"} — see class javadoc. */
    public static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock.withZone(ZoneId.systemDefault()));
    }

    /** One pass as of {@code now} (see {@link #now(Clock)}); returns how many reminders were claimed. Public so tests can pin "now". */
    public int sweep(LocalDateTime now) {
        int claimed = 0;
        for (Candidate candidate : repository.findDue(now, BATCH)) {
            try {
                Optional<Claimed> reminder = new TransactionTemplate(transactionManager)
                        .execute(tx -> repository.claim(candidate.taskId(), candidate.waitingSince(), now));
                if (reminder == null || reminder.isEmpty()) {
                    continue; // moved, switched off, or claimed by another run since the scan
                }
                claimed++;
                notifier.remind(reminder.get(), now);
            } catch (RuntimeException e) {
                // §15: one bad task never stops the sweep.
                log.error("[CRON idle] reminder failed for task {}", candidate.taskId(), e);
            }
        }
        if (claimed > 0) {
            log.info("[CRON idle] {} idle reminder(s) claimed", claimed);
        }
        return claimed;
    }
}
