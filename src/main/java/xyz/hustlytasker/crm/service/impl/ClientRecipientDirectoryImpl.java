package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.BrandKind;
import xyz.hustlytasker.clientchannel.api.ClientAddresses;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.entity.ClientInvite;
import xyz.hustlytasker.crm.entity.ClientInviteSession;
import xyz.hustlytasker.crm.repository.ClientContactRepository;
import xyz.hustlytasker.crm.repository.ClientInviteRepository;
import xyz.hustlytasker.crm.repository.ClientInviteSessionRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * W5-C — {@code crm}'s answer to {@link ClientRecipientDirectory}: a task's live invites, as recipients with their
 * personal links. A contact that left the task's brand / project, an archived contact, a revoked invite, an INTERNAL
 * brand: not a recipient.
 */
@Service
@RequiredArgsConstructor
public class ClientRecipientDirectoryImpl implements ClientRecipientDirectory {

    private final TaskRepository taskRepository;
    private final WorkspaceRepository workspaceRepository;
    private final ClientInviteRepository inviteRepository;
    private final ClientInviteSessionRepository inviteSessionRepository;
    private final ClientContactRepository contactRepository;
    private final TaskBrandScope taskBrandScope;
    private final ClientContactLinks links;
    private final ClientEmailOptOuts optOuts;

    @Override
    @Transactional(readOnly = true)
    public List<ClientRecipient> recipientsForTask(String taskId) {
        if (taskId == null) {
            return List.of();
        }
        Task task = taskRepository.findById(taskId).orElse(null);
        if (task == null || task.getWorkspaceId() == null) {
            return List.of();
        }
        String profileId = workspaceRepository.findById(task.getWorkspaceId()).map(Workspace::getProfileId).orElse(null);
        TaskBrandScope.TaskBrand scope = taskBrandScope.of(task, profileId)
                .filter(s -> s.brand().getBrandKind() != BrandKind.INTERNAL)
                .orElse(null);
        if (scope == null) {
            return List.of();
        }
        List<ClientInvite> invites = inviteRepository.findByWorkspaceIdAndTaskIdAndRevokedAtIsNullOrderByCreatedAtAscIdAsc(
                task.getWorkspaceId(), task.getId());
        if (invites.isEmpty()) {
            return List.of();
        }
        Map<String, ClientContact> contacts = contactRepository.findByProfileIdAndIdIn(profileId,
                        invites.stream().map(ClientInvite::getContactId).distinct().toList()).stream()
                .collect(Collectors.toMap(ClientContact::getId, Function.identity()));
        List<ClientRecipient> out = new ArrayList<>();
        for (ClientInvite invite : invites.stream().filter(i -> contacts.containsKey(i.getContactId()))
                .sorted(ClientInviteServiceImpl.listOrder(contacts)).toList()) {
            ClientContact contact = contacts.get(invite.getContactId());
            if (scope.admitsExisting(contact, invite)) {
                out.add(links.recipient(contact, links.personalLink(invite)));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ClientRecipient> recipientForGuestSession(String guestSessionId) {
        if (guestSessionId == null) {
            return Optional.empty();
        }
        return inviteSessionRepository.findById(guestSessionId)
                .flatMap(s -> inviteRepository.findById(s.getInviteId()))
                .filter(invite -> !invite.isRevoked())
                .flatMap(invite -> contactRepository.findById(invite.getContactId())
                        .filter(contact -> stillOnTask(invite, contact))
                        .map(contact -> links.recipient(contact, links.personalLink(invite))));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isPersonalLinkSession(String guestSessionId) {
        return guestSessionId != null && inviteSessionRepository.existsById(guestSessionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> sessionsOfSamePerson(String guestSessionId) {
        return inviteSessionRepository.findById(guestSessionId)
                .map(session -> inviteSessionRepository
                        .findByWorkspaceIdAndInviteId(session.getWorkspaceId(), session.getInviteId()).stream()
                        .map(ClientInviteSession::getGuestSessionId)
                        .collect(Collectors.toSet()))
                .orElseGet(() -> Collections.singleton(guestSessionId));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean emailOptedOut(String workspaceId, String email) {
        String normalized = ClientAddresses.normalizeEmail(email);
        if (workspaceId == null || normalized == null) {
            return false;
        }
        String profileId = workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
        return optOuts.optedOutAt(profileId, normalized).isPresent();
    }

    private boolean stillOnTask(ClientInvite invite, ClientContact contact) {
        Task task = taskRepository.findById(invite.getTaskId()).orElse(null);
        if (task == null || !invite.getWorkspaceId().equals(task.getWorkspaceId())) {
            return false;
        }
        String profileId = workspaceRepository.findById(task.getWorkspaceId()).map(Workspace::getProfileId).orElse(null);
        return taskBrandScope.of(task, profileId)
                .filter(s -> s.brand().getBrandKind() != BrandKind.INTERNAL)
                .map(s -> s.admitsExisting(contact, invite))
                .orElse(false);
    }
}
