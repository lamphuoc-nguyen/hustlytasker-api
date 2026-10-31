package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.request.InviteToAgencyRequest;
import xyz.hustlytasker.tenant.dto.response.AcceptInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.InviteToAgencyResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;
import xyz.hustlytasker.tenant.entity.InvitationStatus;

import java.util.List;

/**
 * Invitations into an agency, with no folder (V109): accepting gives USER on the Profile and nothing else, and a folder comes
 * with the first task assigned there ({@link FolderAssigneeService}). The rules mirror {@link WorkspaceInvitationService}: the
 * account must exist, one open invitation per pair, 14 days, a seat is spent on accept, and an answer is a CAS. Contract:
 * QA-OUTPUT/agency-invite/API-CONTRACT.md.
 */
public interface ProfileInvitationService {

    /** Profile ADMIN+. Someone already in the agency is 1637, a client of it 1115; an open invitation is refreshed. */
    InviteToAgencyResponse invite(String callerId, String profileId, InviteToAgencyRequest request);

    /** Profile ADMIN+, every status unless {@code statusFilter} names one, newest first. */
    List<WorkspaceInvitationResponse> getInvitations(String callerId, String profileId, InvitationStatus statusFilter);

    /** Profile ADMIN+, allowed while LOCKED (a release, like the folder revoke). Idempotent once the invitation is answered. */
    void revoke(String callerId, String profileId, String invitationId);

    /** Whether {@code invitationId} is an agency invitation addressed to this caller: how the shared inbox routes an answer. */
    boolean isAddressedTo(String callerId, String invitationId);

    AcceptInvitationResponse accept(String callerId, String invitationId);

    void decline(String callerId, String invitationId);

    /** The caller's open agency invitations, for live agencies only. */
    List<WorkspaceInvitationResponse> getMyPendingInvitations(String callerId);
}
