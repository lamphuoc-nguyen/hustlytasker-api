package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;

/**
 * Who may Approve &amp; send a cut to the client — the one rule the approve-send action enforces and the review page
 * shows. Admins always may. The task's assigned editor may when the workspace grants extended editor permissions —
 * except, with "supervisor review every round" on, once the task has been with the client before (every later round goes
 * back through an admin). "Been with the client" is read from the status history, which a new upload doesn't reset.
 */
@Component
@RequiredArgsConstructor
public class ReviewSendPolicy {

    private final WorkspaceSettingsService workspaceSettingsService;
    private final TaskStatusHistoryRepository taskStatusHistoryRepository;

    public boolean maySendToClient(String callerUserId, boolean callerIsAdmin, Task task) {
        if (callerIsAdmin) {
            return true;
        }
        if (task.getAssigneeId() == null || !task.getAssigneeId().equals(callerUserId)) {
            return false;
        }
        WorkspaceSettingsService.ReviewPolicy policy = workspaceSettingsService.reviewPolicy(task.getWorkspaceId());
        if (!policy.extendedEditorPermissions()) {
            return false;
        }
        return !policy.supervisorReviewEveryRound()
                || !taskStatusHistoryRepository.existsByTaskIdAndToStatus(task.getId(), TaskStatusCatalog.REVIEW_A5);
    }
}
