package xyz.hustlytasker.portal.event;

/**
 * Spec v2 §11 rows "Khách yêu cầu sửa" / "Khách duyệt" for the client portal: tell the task's editor and its managers, AFTER
 * the client's decision committed. Carries ids only — who the managers are is read after commit too
 * ({@code TaskManagerResolver}), so nothing that can fail runs inside the decision's transaction (§15: a notice that cannot be
 * sent never undoes the decision; a failed read there would have aborted it).
 *
 * @param assigneeId   the editor, null when the task has none
 * @param assignedById the assigner, for the manager rule (§3); null falls back to every OWNER/ADMIN
 */
public record PortalDecisionNotificationEvent(String taskId,
                                              String workspaceId,
                                              String profileId,
                                              String assigneeId,
                                              String assignedById,
                                              String title,
                                              String body) {
}
