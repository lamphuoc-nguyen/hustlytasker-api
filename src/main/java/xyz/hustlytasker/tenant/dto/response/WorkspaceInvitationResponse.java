package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.InvitationScope;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.ProfileInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.LocalDateTime;

@Data
@Builder
public class WorkspaceInvitationResponse {
    private String id;
    /** One folder, or the whole agency ({@code workspaceId} and {@code workspaceName} null, {@code role} MEMBER). */
    private InvitationScope scope;
    private String workspaceId;
    private String profileId;
    private String invitedUserId;
    /**
     * QA S6 (BUG-S6-004, BUG-S6-006) — who the invite is FOR, carried on the row itself.
     *
     * <p>An invitation is, by definition, for someone who is not a member yet, and every screen that shows one resolved
     * names from a member roster. The roster cannot hold an invitee, so the Invitations table printed the raw
     * {@code invitedUserId} ("ca039239-…") and a search for the username matched nothing. The web contract has declared
     * these two fields all along ("Only set by getInvitationHistory") — nothing ever filled them.
     *
     * <p>Null on {@code getMyPendingInvitations} (the caller is the invitee; the id is their own).
     */
    private String invitedUsername;
    private String invitedUserDisplayName;
    private String invitedUserEmail;
    /**
     * QA S6 (BUG-S6-005) — what the invitee needs in order to answer: which folder, in which agency, from whom.
     *
     * <p>The card on My Invitations said only "Invitation to join as Editor" and when it expires, under a header
     * still showing the invitee's OWN agency — so the one decision it asks for had to be made without knowing whose
     * folder it is. The invitee is not a member of that workspace, so the page cannot look any of this up itself.
     * Null on the admin's history list, which already knows its own folder.
     */
    private String workspaceName;
    private String profileName;
    private String invitedByName;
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
        return fromEntity(invitation, null);
    }

    /** The row as the invitee sees it: which folder, whose agency, who asked. Any null argument leaves its field null. */
    public static WorkspaceInvitationResponse forInvitee(WorkspaceInvitation invitation, String workspaceName,
                                                         String profileId, String profileName, String invitedByName) {
        return builderOf(invitation)
                .workspaceName(workspaceName)
                .profileId(profileId)
                .profileName(profileName)
                .invitedByName(invitedByName)
                .build();
    }

    /** The same row, naming the invitee — {@code invitee} null leaves the three identity fields null. */
    public static WorkspaceInvitationResponse fromEntity(WorkspaceInvitation invitation, xyz.hustlytasker.user.entity.User invitee) {
        return builderOf(invitation)
                .invitedUsername(invitee == null ? null : invitee.getUsername())
                .invitedUserDisplayName(invitee == null ? null : invitee.getDisplayName())
                .invitedUserEmail(invitee == null ? null : invitee.getEmail())
                .build();
    }

    /** An agency invitation as its recipient sees it. */
    public static WorkspaceInvitationResponse forInvitee(ProfileInvitation invitation, String profileName, String invitedByName) {
        return builderOf(invitation)
                .profileName(profileName)
                .invitedByName(invitedByName)
                .build();
    }

    /** An agency invitation on the agency's own list, naming the invitee. */
    public static WorkspaceInvitationResponse fromEntity(ProfileInvitation invitation, xyz.hustlytasker.user.entity.User invitee) {
        return builderOf(invitation)
                .invitedUsername(invitee == null ? null : invitee.getUsername())
                .invitedUserDisplayName(invitee == null ? null : invitee.getDisplayName())
                .invitedUserEmail(invitee == null ? null : invitee.getEmail())
                .build();
    }

    private static WorkspaceInvitationResponseBuilder builderOf(ProfileInvitation invitation) {
        return WorkspaceInvitationResponse.builder()
                .id(invitation.getId())
                .scope(InvitationScope.AGENCY)
                .profileId(invitation.getProfileId())
                .invitedUserId(invitation.getInvitedUserId())
                .role(WorkspaceRole.MEMBER)
                .status(invitation.getStatus())
                .invitedById(invitation.getInvitedById())
                .message(invitation.getMessage())
                .expiresAt(invitation.getExpiresAt())
                .respondedAt(invitation.getRespondedAt())
                .createdAt(invitation.getCreatedAt());
    }

    private static WorkspaceInvitationResponseBuilder builderOf(WorkspaceInvitation invitation) {
        return WorkspaceInvitationResponse.builder()
                .id(invitation.getId())
                .scope(InvitationScope.FOLDER)
                .workspaceId(invitation.getWorkspaceId())
                .invitedUserId(invitation.getInvitedUserId())
                .role(invitation.getRole())
                .status(invitation.getStatus())
                .invitedById(invitation.getInvitedById())
                .message(invitation.getMessage())
                .expiresAt(invitation.getExpiresAt())
                .respondedAt(invitation.getRespondedAt())
                .createdAt(invitation.getCreatedAt());
    }
}
