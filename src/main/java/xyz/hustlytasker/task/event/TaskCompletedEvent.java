package xyz.hustlytasker.task.event;

import xyz.hustlytasker.task.entity.TaskStatusHistory;

import java.time.Instant;

/**
 * Status automation v2 §11 row "Quản lý Hoàn tất" (W5-A) — a task reached Hoàn tất, on ANY path: the status menu, a board
 * drag, the bulk bar, MCP ({@code TaskServiceImpl.updateTaskStatus}) or the review page's "confirm Hoàn tất"
 * ({@code TaskSyncServiceImpl.confirmTaskComplete}). Published once per completion, in the completing transaction, after
 * the status write — listeners run after commit ({@code @TransactionalEventListener}).
 *
 * <p>The editor's notice + wage email (11-11) is already sent by the publishers; this event is for what the task module
 * does not own: the client's "Completed" message (W5-D), only when {@code exposedToClient}.
 *
 * @param fromStatus      the status the task left
 * @param assigneeId      the editor whose pay this locks (never null: R4 refuses completing an unassigned task)
 * @param actorUserId     the admin who completed it
 * @param exposedToClient the task was ever put in front of the client: it carried the client's mark
 *                        ({@code clientReview}: sent, approved or changes requested) or its history has a move into A5
 *                        (every send — Approve &amp; send, T1, an admin's move — writes one)
 * @param trigger         how: MANUAL / DRAG / BULK / AI (status menu family) or GUIDED_BUTTON (review page)
 * @param completedAt     when, as an instant (shown to people in Vietnam time)
 */
public record TaskCompletedEvent(String workspaceId, String taskId, String fromStatus, String assigneeId,
                                 String actorUserId, boolean exposedToClient, TaskStatusHistory.Trigger trigger,
                                 Instant completedAt) {
}
