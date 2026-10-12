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

    /** @param projectId the task's project (sub-client), {@code null} when the task sits on the brand itself */
    public record TaskBrand(Client brand, Integer projectId) {

        public boolean admits(ClientContact contact) {
            return contact != null
                    && !contact.isArchived()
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
        if (client.getParentId() == null) {
            return Optional.of(new TaskBrand(client, null));
        }
        return clientRepository.findByIdAndProfileId(client.getParentId(), profileId)
                .map(brand -> new TaskBrand(brand, client.getId()));
    }
}
