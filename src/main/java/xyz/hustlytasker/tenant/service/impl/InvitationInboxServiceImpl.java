package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.tenant.dto.response.AcceptInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;
import xyz.hustlytasker.tenant.service.InvitationInboxService;
import xyz.hustlytasker.tenant.service.ProfileInvitationService;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Routes by table, nothing else: each answer keeps its own transaction, and an id in neither table stays 1112. */
@Service
@RequiredArgsConstructor
public class InvitationInboxServiceImpl implements InvitationInboxService {

    private final WorkspaceInvitationService workspaceInvitationService;
    private final ProfileInvitationService profileInvitationService;

    @Override
    public List<WorkspaceInvitationResponse> getMyPendingInvitations(String callerId) {
        List<WorkspaceInvitationResponse> all = new ArrayList<>(workspaceInvitationService.getMyPendingInvitations(callerId));
        all.addAll(profileInvitationService.getMyPendingInvitations(callerId));
        all.sort(Comparator.comparing(WorkspaceInvitationResponse::getCreatedAt,
                Comparator.nullsLast(Comparator.<LocalDateTime>naturalOrder().reversed())));
        return all;
    }

    @Override
    public AcceptInvitationResponse accept(String callerId, String invitationId) {
        return profileInvitationService.isAddressedTo(callerId, invitationId)
                ? profileInvitationService.accept(callerId, invitationId)
                : workspaceInvitationService.acceptInvitation(callerId, invitationId);
    }

    @Override
    public void decline(String callerId, String invitationId) {
        if (profileInvitationService.isAddressedTo(callerId, invitationId)) {
            profileInvitationService.decline(callerId, invitationId);
        } else {
            workspaceInvitationService.declineInvitation(callerId, invitationId);
        }
    }
}
