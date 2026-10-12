package xyz.hustlytasker.task.event;

import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Instant;

/**
 * Status automation v2 §11 rows "xác nhận đã sửa" (W5-A) — a fix round was confirmed: A3 → A4 (internal, V3) or A6 → A7
 * (the client's round, V6), on ANY path: the review page's "Confirm fix done" and T3 (review module), a document's Confirm
 * fix done or an admin's status move (task module). Published once per move, in the moving transaction, after the status
 * write — listeners run after commit.
 *
 * <p>The managers' notice (11-5 / 11-10) is already sent by the publishers. This event is for the client message
 * "Revised, pending final approval" (AC37, W5-D): {@link #clientRound()} only.
 *
 * @param assetId    the cut whose fix it is (review paths); null for a document or a status move
 * @param trigger    GUIDED_BUTTON (Confirm fix done), VIDEO_READY (T3: the revised cut finished processing), or the status
 *                   menu family (MANUAL / DRAG / BULK / AI)
 * @param switchCode T3 when the automation did it, else null
 */
public record TaskFixConfirmedEvent(String workspaceId, String taskId, String fromStatus, String toStatus,
                                    String actorUserId, String assetId, TaskStatusHistory.Trigger trigger,
                                    TaskStatusHistory.SwitchCode switchCode, Instant confirmedAt) {

    /** A6 → A7: the client's round — the client may be told the revision is ready for their final approval. */
    public boolean clientRound() {
        return TaskStatusCatalog.REVIEW_A7.equals(toStatus);
    }
}
