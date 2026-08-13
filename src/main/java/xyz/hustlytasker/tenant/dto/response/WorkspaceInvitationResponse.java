package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.LocalDateTime;

@Data
@Builder
public class WorkspaceInvitationResponse {
    private String id;
    private String workspaceId;
    private String invitedUserId;
    private WorkspaceRole role;
    private InvitationStatus status;
    private String invitedById;
    private String message;
    private LocalDateTime expiresAt;
    private LocalDateTime respondedAt;
    private LocalDateTime createdAt;

    // `token` is intentionally excluded — reserved for the not-yet-built email-invite flow
    // (F05 backlog), unused by F03's invitationId-based accept/decline endpoints.
    public static WorkspaceInvitationResponse fromEntity(WorkspaceInvitation invitation) {
        return WorkspaceInvitationResponse.builder()
                .id(invitation.getId())
                .workspaceId(invitation.getWorkspaceId())
                .invitedUserId(invitation.getInvitedUserId())
                .role(invitation.getRole())
                .status(invitation.getStatus())
                .invitedById(invitation.getInvitedById())
                .message(invitation.getMessage())
                .expiresAt(invitation.getExpiresAt())
                .respondedAt(invitation.getRespondedAt())
                .createdAt(invitation.getCreatedAt())
                .build();
    }
}
