package xyz.hustlytasker.portal.event;

import java.time.Instant;

/**
 * Spec v2 §11 rows "Khách yêu cầu sửa" / "Khách duyệt" for the client portal — ONE event per portal decision, published in
 * the decision's transaction after the task's state changed; listeners run AFTER it committed:
 * <ul>
 *   <li>the staff notices ({@code PortalDecisionNotifier}): the task's editor and its managers — who the managers are is read
 *       after commit too ({@code TaskManagerResolver}), so nothing that can fail runs inside the decision's transaction
 *       (§15: a notice that cannot be sent never undoes the decision);</li>
 *   <li>the client messages (W5-D): who the client was — the portal link ({@code shareLinkId}), its client
 *       ({@code clientId}/{@code clientName}) and the link's VERIFIED notify email, if any.</li>
 * </ul>
 * W5-A replaced the pre-rendered Vietnamese {@code title}/{@code body} with the facts: the staff texts are English and
 * written after commit from these fields.
 *
 * @param assigneeId   the editor, null when the task has none
 * @param assignedById the assigner, for the manager rule (§3) — after {@code managerId}; null falls back to every OWNER/ADMIN
 * @param managerId    the Manager picked for the task (V76, QA VQ-16) — first in the manager rule; null when none
 * @param fromStatus   the task's status before the decision; {@code toStatus} after it (equal when it stayed)
 * @param moved        the decision moved the task (V5 under C2)
 * @param taskClosed   Hoàn tất / Đã huỷ / archived — the note is kept, nothing moved (R1, AC17)
 * @param notifyEmail  the portal link's notify email, only when verified; null otherwise
 */
public record PortalDecisionNotificationEvent(String taskId,
                                              String workspaceId,
                                              String profileId,
                                              String assigneeId,
                                              String assignedById,
                                              String managerId,
                                              String taskTitle,
                                              Decision decision,
                                              String shareLinkId,
                                              Integer clientId,
                                              String clientName,
                                              String notifyEmail,
                                              String fromStatus,
                                              String toStatus,
                                              boolean moved,
                                              boolean taskClosed,
                                              Instant decidedAt) {

    public enum Decision { CHANGES_REQUESTED, APPROVED }
}
