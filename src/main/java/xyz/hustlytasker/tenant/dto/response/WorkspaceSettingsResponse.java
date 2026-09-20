package xyz.hustlytasker.tenant.dto.response;

import xyz.hustlytasker.tenant.entity.WorkspaceSettings;

import java.time.LocalDateTime;

/** A workspace's review policies; {@code updatedAt} is null while the workspace still runs on the defaults. */
public record WorkspaceSettingsResponse(
        String workspaceId,
        boolean extendedEditorPermissions,
        boolean supervisorReviewEveryRound,
        String updatedById,
        LocalDateTime updatedAt
) {
    public static WorkspaceSettingsResponse from(WorkspaceSettings s) {
        return new WorkspaceSettingsResponse(s.getWorkspaceId(), s.isExtendedEditorPermissions(),
                s.isSupervisorReviewEveryRound(), s.getUpdatedById(), s.getUpdatedAt());
    }
}
