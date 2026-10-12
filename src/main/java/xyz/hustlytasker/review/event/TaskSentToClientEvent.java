package xyz.hustlytasker.review.event;

import xyz.hustlytasker.task.entity.TaskStatusHistory;

import java.util.List;

/**
 * Spec v2 §9.4 / §11 (W3-A): a task was sent to the client — its link, the "awaiting client" mark and the A5 move have
 * committed together ({@code ClientSendChain}). What is left is the client-facing email to the guests who follow the sent
 * cuts: ONE email per person for the whole send, naming every cut ({@code assetIds}) on the link ({@code shareSlug}).
 *
 * <p>Before W3-A this event carried ONE asset and its listener created the link and wrote the mark after commit, as a
 * best-effort bridge (F07 #27-32); a lost CAS there left an A5 task without its mark, which V7's revoke then ignored. The
 * link and the mark are now part of the send's own transaction; only the email stays after commit, where a mail outage
 * cannot undo a send (§15). Not durable, as before: a failed email is logged, never retried forever.
 *
 * <p><b>W5-A — the ONE "sent to the client" moment</b> for the client messages: published exactly once per send, by every
 * way in (Approve &amp; send, T1, an admin's move into A5 — they all run the chain). Fields added at the end (an event stored
 * before them reads nulls):
 * <ul>
 *   <li>{@code versionIds}: the head version of each sent cut, in {@code assetIds} order — what the client now sees;</li>
 *   <li>{@code trigger} + {@code switchCode}: how — GUIDED_BUTTON (Approve &amp; send), GUIDED_BUTTON + T1 (the automation),
 *       or the status menu family MANUAL / DRAG / BULK / AI (an admin's move).</li>
 *   <li>W5-D {@code taskVersion}: the task's version right after the send's CAS — names THIS send, so the client's
 *       READY_FOR_REVIEW is sent once per person per send (its delivery-log key) and a later send is a new message.</li>
 * </ul>
 *
 * <p>W5-D: the guest email is gone from here — the client message (READY_FOR_REVIEW, English, to the invited contacts and
 * the verified subscribers) is sent by {@code ClientMessageListener}.
 */
public record TaskSentToClientEvent(String workspaceId, String taskId, List<String> assetIds, String shareSlug,
                                    String actorUserId, List<String> versionIds, TaskStatusHistory.Trigger trigger,
                                    TaskStatusHistory.SwitchCode switchCode, Integer taskVersion) {

    /** The W3-A shape (no versions, no trigger, no task version). */
    public TaskSentToClientEvent(String workspaceId, String taskId, List<String> assetIds, String shareSlug,
                                 String actorUserId) {
        this(workspaceId, taskId, assetIds, shareSlug, actorUserId, null, null, null, null);
    }

    /** The W5-A shape (no task version). */
    public TaskSentToClientEvent(String workspaceId, String taskId, List<String> assetIds, String shareSlug,
                                 String actorUserId, List<String> versionIds, TaskStatusHistory.Trigger trigger,
                                 TaskStatusHistory.SwitchCode switchCode) {
        this(workspaceId, taskId, assetIds, shareSlug, actorUserId, versionIds, trigger, switchCode, null);
    }
}
