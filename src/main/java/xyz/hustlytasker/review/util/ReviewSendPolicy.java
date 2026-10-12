package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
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

    /**
     * VX-R10 — the same decision as {@link #maySendToClient}, with the branch that made it. The verdict exists so the
     * project's access check can state <i>why</i> without a second copy of the rule going stale beside this one.
     */
    public enum SendVerdict {
        /** A workspace admin or owner — they may send whatever the settings say. */
        ADMIN(true),
        /** The task's own editor, under a workspace that grants extended editor permissions. */
        ASSIGNEE(true),
        /** Not this task's editor, so not their send to make. */
        NOT_ASSIGNEE(false),
        /** The workspace keeps sending with admins ("Extended editor permissions" off). */
        EXTENDED_PERMISSIONS_OFF(false),
        /** Extended permissions are on, but this task has been with the client before and every later round needs an admin. */
        SUPERVISOR_EVERY_ROUND(false);

        private final boolean allowed;

        SendVerdict(boolean allowed) {
            this.allowed = allowed;
        }

        public boolean isAllowed() {
            return allowed;
        }
    }

    public SendVerdict sendVerdict(String callerUserId, boolean callerIsAdmin, Task task) {
        if (callerIsAdmin) {
            return SendVerdict.ADMIN;
        }
        if (task.getAssigneeId() == null || !task.getAssigneeId().equals(callerUserId)) {
            return SendVerdict.NOT_ASSIGNEE;
        }
        WorkspaceSettingsService.ReviewPolicy policy = workspaceSettingsService.reviewPolicy(task.getWorkspaceId());
        if (!policy.extendedEditorPermissions()) {
            return SendVerdict.EXTENDED_PERMISSIONS_OFF;
        }
        if (policy.supervisorReviewEveryRound() && hasBeenSentToClient(task)) {
            return SendVerdict.SUPERVISOR_EVERY_ROUND;
        }
        return SendVerdict.ASSIGNEE;
    }

    public boolean maySendToClient(String callerUserId, boolean callerIsAdmin, Task task) {
        return sendVerdict(callerUserId, callerIsAdmin, task).isAllowed();
    }

    /**
     * VX-R01 — may this person be shown the task's client link? Sending a link is sending the work, so it follows
     * {@link #maySendToClient}; once the task has been with the client the link is already out there, and whoever works
     * on the task may SEE it. Seeing is all the second half grants: creating a link, or putting another cut on the live
     * one, still needs {@link #maySendToClient} (R5 — {@code SharesServiceImpl.getOrCreateClientBoardForAsset}).
     */
    public boolean mayRevealClientLink(String callerUserId, boolean callerIsAdmin, Task task) {
        return maySendToClient(callerUserId, callerIsAdmin, task) || hasBeenSentToClient(task);
    }

    /** The one rule above, as a guard: {@code 1402} when the team's permissions say no. */
    public void requireMayRevealClientLink(String callerUserId, boolean callerIsAdmin, Task task) {
        if (!mayRevealClientLink(callerUserId, callerIsAdmin, task)) {
            throw new AppException(ErrorCode.REVIEW_CLIENT_LINK_NOT_ALLOWED);
        }
    }

    /** Has this task ever been in the client's hands? Read from the status history, so a new upload doesn't reset it. */
    public boolean hasBeenSentToClient(Task task) {
        return taskStatusHistoryRepository.existsByTaskIdAndToStatus(task.getId(), TaskStatusCatalog.REVIEW_A5);
    }
}
