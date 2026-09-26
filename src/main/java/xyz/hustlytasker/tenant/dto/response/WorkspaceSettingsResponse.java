package xyz.hustlytasker.tenant.dto.response;

import xyz.hustlytasker.tenant.entity.ClientDownloadPolicy;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;

import java.time.LocalDateTime;

/** A workspace's review policies; {@code updatedAt} is null while the workspace still runs on the defaults. */
public record WorkspaceSettingsResponse(
        String workspaceId,
        boolean extendedEditorPermissions,
        boolean supervisorReviewEveryRound,
        boolean advanceParentOnOutputsApproved,
        boolean reopenAfterClientFeedback,
        boolean autoSubmitRevisedVersions,
        ClientDownloadPolicy clientDownloadPolicy,
        String updatedById,
        LocalDateTime updatedAt
) {
    public static WorkspaceSettingsResponse from(WorkspaceSettings s) {
        return new WorkspaceSettingsResponse(s.getWorkspaceId(), s.isExtendedEditorPermissions(),
                s.isSupervisorReviewEveryRound(), s.isAdvanceParentOnOutputsApproved(), s.isReopenAfterClientFeedback(),
                s.isAutoSubmitRevisedVersions(), s.getClientDownloadPolicy(), s.getUpdatedById(), s.getUpdatedAt());
    }
}
