package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.task.entity.Task;

import java.util.Optional;

/**
 * W5-C — which contacts a task's messages may reach: the task's {@code clientId} is its brand (a root client) or one of
 * the brand's projects (a sub-client). A contact qualifies when it belongs to that brand, is not archived, and is either
 * brand-wide or scoped to the task's project. Asked when inviting, when a personal link is opened, and when the directory
 * lists recipients — so a task moved to another brand stops reaching the old brand's contacts everywhere at once.
 */
@Component
@RequiredArgsConstructor
public class TaskBrandScope {

    private final ClientRepository clientRepository;
    private final xyz.hustlytasker.task.repository.ProjectFolderRepository folderRepository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** Order new invitations against folder activation; the caller holds a write transaction. */
    void lockFolderForInvite(Task task) {
        if (task.getProjectFolderId() != null) {
            folderRepository.findLockedByIdAndWorkspaceId(task.getProjectFolderId(), task.getWorkspaceId());
        }
    }

    /** @param projectId the task's project (sub-client), {@code null} when the task sits on the brand itself */
    public record TaskBrand(Client brand, Integer projectId, String workspaceId, String folderId,
                            boolean independent, java.util.Set<String> existingInviteIds) {

        public boolean admits(ClientContact contact) {
            return admitsProject(contact) && (independent
                    ? folderId.equals(contact.getProjectFolderId()) : contact.getProjectFolderId() == null);
        }

        /** Activation preserves only the previously authorized task-specific invitation. */
        public boolean admitsExisting(ClientContact contact, xyz.hustlytasker.crm.entity.ClientInvite invite) {
            return admits(contact) || (independent && contact != null && contact.getProjectFolderId() == null
                    && admitsProject(contact) && existingInviteIds.contains(invite.getId()));
        }

        private boolean admitsProject(ClientContact contact) {
            return contact != null
                    && !contact.isArchived()
                    // Shared originals are kept only for existing invitations. A workspace copy never crosses workspaces.
                    && (contact.getWorkspaceId() == null || contact.getWorkspaceId().equals(workspaceId))
                    && brand.getId().equals(contact.getClientId())
                    && (contact.getProjectId() == null || contact.getProjectId().equals(projectId));
        }
    }

    /** Empty when the task has no client, or its client is not in this profile. */
    public Optional<TaskBrand> of(Task task, String profileId) {
        if (task.getClientId() == null || profileId == null) {
            return Optional.empty();
        }
        Client client = clientRepository.findByIdAndProfileId(task.getClientId(), profileId).orElse(null);
        if (client == null) {
            return Optional.empty();
        }
        var folder = task.getProjectFolderId() == null ? null
                : folderRepository.findByIdAndWorkspaceId(task.getProjectFolderId(), task.getWorkspaceId()).orElse(null);
        boolean independent = task.getProjectFolderId() != null
                && (folder == null || "INDEPENDENT".equals(folder.getResourceMode()));
        java.util.Set<String> existing = independent ? new java.util.HashSet<>(jdbc.queryForList(
                "SELECT \"inviteId\" FROM \"FolderExistingInvite\" WHERE \"projectFolderId\"=? AND \"workspaceId\"=? AND \"taskId\"=?",
                String.class, task.getProjectFolderId(), task.getWorkspaceId(), task.getId())) : java.util.Set.of();
        if (client.getParentId() == null) {
            return Optional.of(new TaskBrand(client, null, task.getWorkspaceId(), task.getProjectFolderId(), independent, existing));
        }
        return clientRepository.findByIdAndProfileId(client.getParentId(), profileId)
                .map(brand -> new TaskBrand(brand, client.getId(), task.getWorkspaceId(), task.getProjectFolderId(), independent, existing));
    }
}
