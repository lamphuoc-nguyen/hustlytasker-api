package xyz.hustlytasker.task.util;

import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

@Component
public class TaskTransitionGuard {

    /**
     * Permissive transition validation. Always returns true in permissive mode.
     */
    public boolean canTransition(String from, String to) {
        return true;
    }

    /**
     * Enforce active security checks:
     * 1. Non-admin can only update their own assigned task (throw TASK_NOT_ASSIGNEE).
     * 2. Non-admin cannot move a task into terminal or client-facing status (throw TASK_ADMIN_ONLY_STATUS).
     */
    public void ensureCallerAllowed(String callerUserId, WorkspaceRole callerRole, Task task, String newStatus) {
        boolean isAdmin = callerRole == WorkspaceRole.OWNER || callerRole == WorkspaceRole.ADMIN;
        if (!isAdmin) {
            if (task.getAssigneeId() == null || !task.getAssigneeId().equals(callerUserId)) {
                throw new AppException(ErrorCode.TASK_NOT_ASSIGNEE);
            }
            if (TaskStatusCatalog.TERMINAL.contains(newStatus) || TaskStatusCatalog.CLIENT_FACING.contains(newStatus)) {
                throw new AppException(ErrorCode.TASK_ADMIN_ONLY_STATUS);
            }
        }
    }
}