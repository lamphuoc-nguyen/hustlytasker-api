package xyz.hustlytasker.task.util;

import xyz.hustlytasker.task.entity.Task;

/**
 * Spec v2 §9.4 / R5 / R6 (W3) — "send this task to the client", asked by {@code TaskService.updateTaskStatus} when an
 * admin moves a task into A5 by hand (status menu, board drag, bulk bar, MCP). A status written alone would show the
 * client nothing: the move IS the send, so it runs the same chain as the review page's "Approve &amp; send" — the task's
 * client link created or reused with the finished cuts on it, the "awaiting client" mark, the delivery link rule, the
 * history row and the guest emails after commit.
 *
 * <p>The links and cuts are the review module's; {@code review} already depends on {@code task}, so {@code task} declares
 * the question and {@code review} answers it — the {@link ClientLinkLookup} shape, no cycle.
 */
public interface ClientSender {

    /**
     * Sends {@code task} to the client in the caller's transaction (MANDATORY). The caller has already checked who may
     * move it (admins only — R6; an editor's "Extended editor permissions" only work through the review page's button)
     * and the R4/R9 invariants.
     *
     * @param expectedVersion the task version the caller read (CAS, R7)
     * @param productLink          the delivery link the move carries (the request's, else the task's)
     * @param productLinkByManager whether a manager typed {@code productLink} (this move, or earlier — V69). §9.4: only
     *                             then is it kept; empty, an old review link or the editor's own submission is replaced
     *                             by the task's review link
     * @param history              who and what set the move off (trigger MANUAL/DRAG/BULK/AI, actor); from/to are filled in
     * @return the task as sent (A5, mark set)
     * @throws xyz.hustlytasker.common.exception.AppException {@code TASK_CLIENT_REVIEW_NOTHING_TO_SEND} when no live cut
     *         has finished processing, {@code TASK_VERSION_CONFLICT} when the task changed since it was read
     */
    Task sendOnStatusMove(String callerUserId, Task task, int expectedVersion, String productLink,
                          boolean productLinkByManager, TaskStatusChange history);
}
