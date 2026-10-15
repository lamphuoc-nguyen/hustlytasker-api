package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.hustlytasker.billing.service.AgencyBrand;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.BrandKind;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.response.ClientInviteLandingResponse;
import xyz.hustlytasker.crm.dto.response.ClientInviteResponse;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.entity.ClientInvite;
import xyz.hustlytasker.crm.entity.ClientInviteSession;
import xyz.hustlytasker.crm.repository.ClientContactRepository;
import xyz.hustlytasker.crm.repository.ClientInviteRepository;
import xyz.hustlytasker.crm.repository.ClientInviteSessionRepository;
import xyz.hustlytasker.crm.service.ClientInviteService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.review.contact.ContactShareAccess;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ClientInviteServiceImpl implements ClientInviteService {

    private final TaskAccessGuard taskAccessGuard;
    private final TaskRepository taskRepository;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;
    private final ClientContactRepository contactRepository;
    private final ClientInviteRepository inviteRepository;
    private final ClientInviteSessionRepository inviteSessionRepository;
    private final TaskBrandScope taskBrandScope;
    private final ClientContactLinks links;
    private final ContactShareAccess contactShareAccess;
    private final ClientInviteAccess inviteAccess;
    private final ClientInviteMessageDispatcher dispatcher;
    private final AgencyBrandService agencyBrandService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    // ================================================================================ staff

    @Override
    @Transactional
    public List<ClientInviteResponse> invite(String callerUserId, String taskId, List<String> contactIds) {
        Task task = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = taskAccessGuard.loadActiveWorkspace(task.getWorkspaceId());
        String profileId = profileIdOf(workspace);
        entitlementsService.assertWriteAllowed(profileId);
        if (Boolean.TRUE.equals(task.getIsArchived())) {
            throw new AppException(ErrorCode.TASK_ARCHIVED);
        }
        taskBrandScope.lockFolderForInvite(task);
        TaskBrandScope.TaskBrand scope = taskBrandScope.of(task, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CLIENT_INVITE_TASK_HAS_NO_BRAND));
        if (scope.brand().getBrandKind() == BrandKind.INTERNAL) {
            throw new AppException(ErrorCode.CLIENT_INVITE_INTERNAL_BRAND);
        }
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(contactIds == null ? List.of() : contactIds));
        Map<String, ClientContact> contacts = contactRepository.findByProfileIdAndIdIn(profileId, ids).stream()
                .collect(Collectors.toMap(ClientContact::getId, Function.identity()));
        for (String id : ids) {
            ClientContact contact = contacts.get(id);
            if (contact == null || !task.getWorkspaceId().equals(contact.getWorkspaceId())) {
                throw new AppException(ErrorCode.CLIENT_CONTACT_NOT_FOUND);
            }
            if (!scope.admits(contact)) {
                throw new AppException(ErrorCode.CLIENT_INVITE_CONTACT_NOT_ELIGIBLE);
            }
        }

        LocalDateTime now = LocalDateTime.now(clock);
        List<ClientInviteResponse> out = new ArrayList<>();
        List<ClientInviteMessageDispatcher.InviteMessage> messages = new ArrayList<>();
        for (String id : ids) {
            ClientContact contact = contacts.get(id);
            String token = ClientContactLinks.newToken();
            String inviteId = UUID.randomUUID().toString();
            boolean created = inviteRepository.insertIfNoLiveInvite(inviteId, task.getWorkspaceId(), contact.getId(),
                    task.getId(), ClientContactLinks.hash(token), links.encrypt(token), callerUserId, now) == 1;
            ClientInvite invite = inviteRepository
                    .findByWorkspaceIdAndTaskIdAndContactIdAndRevokedAtIsNull(task.getWorkspaceId(), task.getId(),
                            contact.getId())
                    .orElseThrow(() -> new IllegalStateException("live invite vanished for contactId=" + contact.getId()));
            String personalLink = created ? links.personalLink(token) : links.personalLink(invite);
            if (created) {
                audit(task.getWorkspaceId(), profileId, callerUserId, "crm.client_invite_created", invite.getId(),
                        Map.of("taskId", task.getId(), "contactId", contact.getId()));
            }
            out.add(toResponse(invite, contact, !created));
            // Every time, also on reuse: the messenger sends each channel at most once per invite (a claimed row, even a
            // FAILED one, is never sent again), so inviting again only reaches a channel the agency enabled since.
            messages.add(new ClientInviteMessageDispatcher.InviteMessage(ClientMessage.builder()
                    .kind(ClientMessageKind.INVITE)
                    .workspaceId(task.getWorkspaceId())
                    .taskId(task.getId())
                    .taskTitle(task.getTitle())
                    .eventKey("client-invite:" + invite.getId())
                    .build(), links.recipient(contact, personalLink)));
        }
        afterCommit(() -> dispatcher.dispatch(messages));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ClientInviteResponse> listInvites(String callerUserId, String taskId) {
        Task task = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = workspaceRepository.findById(task.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        String profileId = profileIdOf(workspace);
        List<ClientInvite> invites = inviteRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(
                task.getWorkspaceId(), task.getId());
        Map<String, ClientContact> contacts = contactRepository.findByProfileIdAndIdIn(profileId,
                        invites.stream().map(ClientInvite::getContactId).distinct().toList()).stream()
                .collect(Collectors.toMap(ClientContact::getId, Function.identity()));
        return invites.stream()
                .filter(i -> contacts.containsKey(i.getContactId()))
                .sorted(listOrder(contacts))
                .map(i -> toResponse(i, contacts.get(i.getContactId()), null))
                .toList();
    }

    /**
     * Oldest first; the invites of one click share their timestamp, so those go A to Z by contact name (then id) — a
     * stable order for the Share dialog and for the recipients of a message, instead of whatever random ids give.
     */
    static Comparator<ClientInvite> listOrder(Map<String, ClientContact> contacts) {
        return Comparator.comparing(ClientInvite::getCreatedAt)
                .thenComparing(i -> contacts.get(i.getContactId()).getName(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ClientInvite::getId);
    }

    @Override
    @Transactional
    public void revoke(String callerUserId, String taskId, String inviteId) {
        Task task = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = taskAccessGuard.loadActiveWorkspace(task.getWorkspaceId());
        String profileId = profileIdOf(workspace);
        entitlementsService.assertWriteAllowed(profileId);
        ClientInvite invite = inviteRepository.findByIdAndWorkspaceIdAndTaskId(inviteId, task.getWorkspaceId(), task.getId())
                .orElseThrow(() -> new AppException(ErrorCode.CLIENT_INVITE_NOT_FOUND));
        if (invite.isRevoked()) {
            return;
        }
        // W5 review fix: a conditional UPDATE, not an entity save — an open() that read the invite before this revoke can
        // no longer write revokedAt = NULL back, and the row lock orders the two (see markOpenedIfLive).
        if (inviteRepository.revokeIfLive(invite.getId(), callerUserId, LocalDateTime.now(clock)) == 0) {
            return; // revoked meanwhile: same answer twice
        }
        // The link stops opening; the sessions it already opened end too (their tokens stop working at once), and so do
        // the unlocks a password link gave them. A client who already landed still knows the /r/ slug: fully cutting
        // access means revoking or rotating the task's client link (FE: offer it here).
        inviteAccess.endAccess(List.of(invite.getId()));
        audit(task.getWorkspaceId(), profileId, callerUserId, "crm.client_invite_revoked", invite.getId(),
                Map.of("taskId", task.getId(), "contactId", invite.getContactId()));
    }

    // ================================================================================ public

    @Override
    @Transactional
    public ClientInviteLandingResponse open(String token, String userAgent) {
        if (token == null || token.isBlank()) {
            throw unavailable();
        }
        ClientInvite invite = inviteRepository.findByTokenHash(ClientContactLinks.hash(token.trim()))
                .filter(i -> !i.isRevoked())
                .orElseThrow(ClientInviteServiceImpl::unavailable);
        // W5 review fix — FIRST, before anything is handed out: claim the open with a conditional UPDATE (0 rows = revoked
        // meanwhile) and read the contact FOR SHARE. The row locks order this open against a concurrent revoke (invite)
        // or archive (contact, FOR UPDATE there): whichever comes second sees the first — a revoked invite / archived
        // contact is refused here, and a revoke / archive that waited for this open ends the session it created.
        LocalDateTime now = LocalDateTime.now(clock);
        if (inviteRepository.markOpenedIfLive(invite.getId(), now) == 0) {
            throw unavailable();
        }
        ClientContact contact = contactRepository.findByIdForShare(invite.getContactId())
                .filter(c -> !c.isArchived())
                .orElseThrow(ClientInviteServiceImpl::unavailable);
        Workspace workspace = workspaceRepository.findById(invite.getWorkspaceId())
                .filter(w -> w.getStatus() == WorkspaceStatus.ACTIVE)
                .orElseThrow(ClientInviteServiceImpl::unavailable);
        Task task = taskRepository.findById(invite.getTaskId())
                .filter(t -> workspace.getId().equals(t.getWorkspaceId()))
                .orElseThrow(ClientInviteServiceImpl::unavailable);
        // The task may have moved to another brand since: the old brand's contact no longer belongs on it.
        boolean stillEligible = taskBrandScope.of(task, workspace.getProfileId())
                .filter(scope -> scope.brand().getBrandKind() != BrandKind.INTERNAL)
                .map(scope -> scope.admitsExisting(contact, invite))
                .orElse(false);
        if (!stillEligible) {
            throw unavailable();
        }

        AgencyBrand agency = agencyOf(workspace.getId());

        Optional<ContactShareAccess.ContactLanding> landing = contactShareAccess.openForContact(workspace.getId(),
                task.getId(), contact.getName(), contact.getEmail(), userAgent);
        if (landing.isEmpty()) {
            // R5: nothing was sent (or the sent cut was replaced): the client sees no content, only that we will message.
            return ClientInviteLandingResponse.builder()
                    .status(ClientInviteLandingResponse.Status.NOTHING_TO_REVIEW)
                    .name(contact.getName())
                    .agencyName(agency.agencyName())
                    .agencyLogoUrl(agency.logoUrl())
                    .build();
        }
        ContactShareAccess.ContactLanding l = landing.get();
        inviteSessionRepository.save(ClientInviteSession.builder()
                .guestSessionId(l.guestSessionId())
                .inviteId(invite.getId())
                .workspaceId(workspace.getId())
                .createdAt(now)
                .shareLinkUnlockId(l.shareLinkUnlockId())
                .build());
        return ClientInviteLandingResponse.builder()
                .status(ClientInviteLandingResponse.Status.READY)
                .slug(l.slug())
                .guestToken(l.guestToken())
                .unlockToken(l.unlockToken())
                .name(l.name())
                .email(l.email())
                .agencyName(agency.agencyName())
                .agencyLogoUrl(agency.logoUrl())
                .build();
    }

    // ================================================================================ helpers

    private ClientInviteResponse toResponse(ClientInvite invite, ClientContact contact, Boolean reused) {
        ClientInviteResponse.Status status = invite.isRevoked() ? ClientInviteResponse.Status.REVOKED
                : contact.isArchived() ? ClientInviteResponse.Status.CONTACT_ARCHIVED
                : invite.getLastOpenedAt() != null ? ClientInviteResponse.Status.OPENED
                : ClientInviteResponse.Status.ACTIVE;
        return ClientInviteResponse.builder()
                .id(invite.getId())
                .taskId(invite.getTaskId())
                .contactId(contact.getId())
                .contactName(contact.getName())
                .contactProjectId(contact.getProjectId())
                .channels(ClientContactLinks.channels(contact).stream().map(Enum::name).toList())
                .status(status)
                .reused(reused)
                .createdById(invite.getCreatedById())
                .createdAt(invite.getCreatedAt())
                .lastOpenedAt(invite.getLastOpenedAt())
                .revokedAt(invite.getRevokedAt())
                .build();
    }

    private static String profileIdOf(Workspace workspace) {
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }

    private AgencyBrand agencyOf(String workspaceId) {
        try {
            AgencyBrand brand = agencyBrandService.forWorkspace(workspaceId);
            return brand == null ? AgencyBrand.unknown() : brand;
        } catch (RuntimeException e) {
            log.warn("W5-C: agency brand unavailable for workspaceId={}", workspaceId, e);
            return AgencyBrand.unknown();
        }
    }

    /** One refusal for every dead personal link — which reason is internal (the /r/ gate's SHARE_UNAVAILABLE rule). */
    private static AppException unavailable() {
        return new AppException(ErrorCode.CLIENT_INVITE_UNAVAILABLE);
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        action.run();
                    } catch (RuntimeException e) {
                        log.error("W5-C: invite messages could not be queued", e);
                    }
                }
            });
        } else {
            action.run();
        }
    }

    private void audit(String workspaceId, String profileId, String callerUserId, String action, String inviteId,
                       Map<String, Object> after) {
        try {
            auditLogService.record(workspaceId, profileId, callerUserId, action, "ClientInvite", inviteId, null, after);
        } catch (RuntimeException e) {
            log.warn("crm.client_invite.audit_write_failed action={}", action, e);
        }
    }
}
