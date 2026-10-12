package xyz.hustlytasker.review.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Spec v2 §7.2 T2 (V5a) — "Reopen after new feedback": a client who comments on the cut sent to them without pressing
 * "Request changes" reopens the task (A5 → A6, as if they had pressed it) {@link #REOPEN_DELAY} after their LAST
 * qualifying comment, so related notes land as one round.
 *
 * <p><b>The window</b> of a task is open while ALL of these hold — one SQL definition answers both the job and the client's
 * review page, so the page can never promise a reopen the job will not do:
 * <ul>
 *   <li>T2 is in effect for the workspace (T2 and C2 both on — {@code AutomationSwitches.t2Effective}).</li>
 *   <li>The task is at A5, not archived, the client still deciding ({@code clientReview = AWAITING}: an Approve or a
 *       Request changes closes it).</li>
 *   <li>There is a PUBLIC comment written by the CLIENT (a guest session, never staff) on the head version of a cut that is
 *       on the task's live client link — the version awaiting the client — written after T2 started counting
 *       ({@code reopenAfterClientFeedbackSince}, §7.1 non-retroactive, AC51) and after the task was last sent (A5).</li>
 * </ul>
 * Anything that takes the task out of A5 (V7 new cut, a manager's move, cancel), revokes the link, or switches T2/C2 off
 * closes the window — nothing to cancel, the next read simply finds none (R12).
 */
public interface ClientFeedbackReopenService {

    /** §7.2 T2: fixed 30 minutes after the client's last comment (shown in the settings UI and on the client's page). */
    Duration REOPEN_DELAY = Duration.ofMinutes(30);

    /**
     * An open window: the task, and the client's latest qualifying comment (the one that set the timer).
     *
     * @param lastCommentAt server wall time, like every {@code createdAt} column
     */
    record Window(String taskId, String workspaceId, String commentId, LocalDateTime lastCommentAt, String assetId,
                  String versionId) {

        /** When the reopen falls due, in server wall time. */
        public LocalDateTime firesAt() {
            return lastCommentAt.plus(REOPEN_DELAY);
        }
    }

    /** Windows whose 30 minutes have run out — the job's work list, oldest first. */
    List<Window> dueWindows(int limit);

    /**
     * Fire one window the job found due: re-checks everything inside its own transaction (R12 switches, the window, a
     * newer comment), then A5 → A6 + {@code clientReview = CHANGES} with one history row (CLIENT_SILENCE, T2) and one
     * notice to editor + managers. A window closed in the meantime (a client click, a manager's move) is skipped with a
     * history row, once per window (R8).
     *
     * @return true when the task moved
     */
    boolean reopen(Window due);

    /**
     * §12 / §7.2 T2 step 4 — when each task with an open window will reopen (UTC). Tasks without one are absent: T2 not
     * in effect, no qualifying comment, or the task no longer waiting on the client. Read by the client's own page (shown
     * on the task's client link, never on another link of the same cut) and — W7 — by the staff review page
     * ({@code TaskReviewAssetResponse.reopensAt}), so the team sees the very time the job will act on.
     */
    Map<String, Instant> reopensAt(Collection<String> taskIds);

    /**
     * {@link #reopensAt} for a guest who just commented on this version through the link {@code shareSlug}; null when the
     * task has no open window — or when that link is not the task's client link: a viewer of a staff-made link (a director,
     * a subcontractor) is not the client, and their notes never reopen the task (§7.2 T2 step 6).
     */
    Instant reopensAtForGuestComment(String shareSlug, String versionId);
}
