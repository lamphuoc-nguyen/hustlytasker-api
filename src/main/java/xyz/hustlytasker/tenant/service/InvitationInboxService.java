package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.response.AcceptInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;

import java.util.List;

/**
 * One inbox for the invitee: {@code /api/v1/invitations} lists and answers folder and agency invitations alike, so the page and
 * the badges do not care which table an invitation lives in.
 */
public interface InvitationInboxService {

    /** Every open invitation of the caller, newest first; each row says its {@code scope}. */
    List<WorkspaceInvitationResponse> getMyPendingInvitations(String callerId);

    AcceptInvitationResponse accept(String callerId, String invitationId);

    void decline(String callerId, String invitationId);
}
