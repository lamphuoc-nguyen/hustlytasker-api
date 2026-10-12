package xyz.hustlytasker.task.util;

/**
 * Spec v2 §9.4 / R5 (W4) — "does the client hold a working link to this task right now?", asked before an admin puts a
 * task into A5/A6/A7 by hand ({@code TASK_CLIENT_REVIEW_SEND_REQUIRED}): a status written without a link shows the client
 * nothing.
 *
 * <p>The answer is the link itself, not {@code Task.clientReview}: that mark is cleared by V7 only, so a link the admin
 * revoked on the Storage page, or one that expired, would still read as live. The links are the review module's
 * ({@code ShareLink}); {@code review} already depends on {@code task}, so {@code task} declares the question and
 * {@code review} answers it — the {@code MonthlyRankQuery} shape (F13 D1), no cycle.
 */
public interface ClientLinkLookup {

    /** The task has a client link (its CLIENT_BOARD) that is neither revoked nor expired. */
    boolean hasLiveClientLink(String workspaceId, String taskId);
}
