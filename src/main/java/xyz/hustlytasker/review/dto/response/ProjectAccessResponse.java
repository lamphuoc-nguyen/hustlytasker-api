package xyz.hustlytasker.review.dto.response;

import java.util.List;

/**
 * VX-R10 — what each member of the workspace may actually do in one project, decided by the same guards the endpoints
 * enforce with rather than by a second copy of the rules.
 *
 * <p>Every answer is about <b>this</b> project, and the send/move answers about <b>one</b> task of it, so two roles can
 * be compared on the same object instead of on two different examples.
 */
public record ProjectAccessResponse(
        Integer clientId,
        /** The task the send/move answers were computed for; null when the caller picked none. */
        String taskId,
        String taskTitle,
        /** This task's editor — the person most of the per-task rules turn on. */
        String taskAssigneeId,
        /** The workspace's own review settings, because two of the answers below turn on them. */
        boolean extendedEditorPermissions,
        boolean supervisorReviewEveryRound,
        /** Whether the task has ever been with the client — what "every later round" is counted from. */
        boolean taskSentToClientBefore,
        List<MemberAccess> members
) {

    /** One member of the workspace, with their two roles and what those roles let them do here. */
    public record MemberAccess(
            String userId,
            /** Their role in this workspace: OWNER, ADMIN or MEMBER. */
            String workspaceRole,
            /** Their role in the agency, or null when they have no agency access row. */
            String profileRole,
            List<Answer> answers
    ) {
    }

    public record Answer(
            Capability capability,
            Verdict verdict,
            /** Which branch of the rule decided it — the frontend turns this into a sentence. */
            String reason
    ) {
    }

    public enum Capability {
        /** See this project at all: the Brands tree is a workspace-admin list. */
        OPEN_PROJECT,
        /** Brief, links and subfolders — the agency's client tree, so an agency admin too. */
        EDIT_PROJECT,
        /** Create, edit and assign tasks in this project. */
        CREATE_TASK,
        /** Move the chosen task through the pipeline. */
        MOVE_TASK,
        /** Approve &amp; send the chosen task's cut to the client. */
        SEND_TO_CLIENT,
        /** Create or be shown the chosen task's client link. */
        CLIENT_LINK
    }

    public enum Verdict {
        ALLOWED,
        DENIED,
        /** Only answerable against a task, and none was chosen. */
        NEEDS_TASK
    }
}
