package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService.Window;

import java.util.List;

/**
 * Spec v2 §7.2 T2 (V5a) "Reopen after new feedback". A client who comments on the cut sent to them (without pressing
 * Request changes) reopens the task {@link ClientFeedbackReopenService#REOPEN_DELAY} after their last comment, so a burst
 * of related notes lands as one round instead of one reopen per note.
 *
 * <p>Each minute: the windows whose 30 minutes ran out ({@link ClientFeedbackReopenService#dueWindows} — what counts is
 * defined there, once), each fired in its own transaction ({@link ClientFeedbackReopenService#reopen}), which re-checks
 * the switches (R12) and the window before its CAS. Nothing is "scheduled" per task: switching T2/C2 off, the client
 * deciding, or the task leaving A5 closes the window, so there is no pending timer to cancel.
 *
 * <p>Locked across instances ({@link ScheduledJobLock}): two instances firing the same window would move it once (CAS)
 * but leave a misleading "cancelled" row from the loser.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClientFeedbackReopenJob {

    /** {@link ScheduledJobLock} name: one sweep across the cluster. */
    public static final String LOCK_NAME = "review.client-feedback-reopen";

    /** Per sweep; the rest are found again a minute later. */
    static final int BATCH = 200;

    private final ClientFeedbackReopenService reopenService;
    private final ScheduledJobLock scheduledJobLock;

    @Scheduled(cron = "0 * * * * *")
    public void reopenQuietFeedback() {
        scheduledJobLock.runExclusive(LOCK_NAME, this::sweep);
    }

    void sweep() {
        List<Window> due = reopenService.dueWindows(BATCH);
        int reopened = 0;
        for (Window window : due) {
            try {
                if (reopenService.reopen(window)) {
                    reopened++;
                }
            } catch (RuntimeException e) {
                // One task's failure must not stop the rest; it is picked up again next minute.
                log.error("T2: reopen after client feedback failed for taskId={}", window.taskId(), e);
            }
        }
        if (reopened > 0) {
            log.info("T2: reopened {} task(s) after client feedback went quiet", reopened);
        }
    }
}
