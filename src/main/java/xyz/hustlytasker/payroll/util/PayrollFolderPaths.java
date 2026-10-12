package xyz.hustlytasker.payroll.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.3) — the Brand › Project › Sub-folder path of a task, named exactly as V82
 * rebuilt the legacy snapshots: {@code clientName} = the task's own client (a Brand or a Project), {@code brandName} = the Brand
 * above it (itself for a Brand), {@code projectName} = the Project (null when the task hangs off a Brand directly),
 * {@code projectFolderName} = the Sub-folder (only a folder of the same workspace).
 *
 * <p>Used for the live breakdown of an OPEN period (Salary page, "My pay"); a LOCKED/CLOSED period reads the names stored
 * in its {@code PayrollPeriodItem} rows instead. Ids come from tasks already scoped to one workspace, never from a request.
 * Two queries per call (clients + their brands, folders), whatever the number of tasks.
 */
@Component
@RequiredArgsConstructor
public class PayrollFolderPaths {

    private final ClientRepository clientRepository;
    private final ProjectFolderRepository projectFolderRepository;

    /** One task's path; every name may be null (no client, deleted client, no Sub-folder). */
    public record Path(Integer clientId, String clientName, String brandName, String projectName,
                       String projectFolderId, String projectFolderName) {
    }

    /** Resolver over the given client and Sub-folder ids of {@code workspaceId}'s tasks. */
    public Resolver forTasks(String workspaceId, Collection<Integer> clientIds, Collection<String> projectFolderIds) {
        Map<Integer, Client> clients = new HashMap<>();
        Set<Integer> wanted = new HashSet<>();
        clientIds.stream().filter(Objects::nonNull).forEach(wanted::add);
        if (!wanted.isEmpty()) {
            clientRepository.findAllById(wanted).forEach(c -> clients.put(c.getId(), c));
            Set<Integer> parents = new HashSet<>();
            clients.values().stream().map(Client::getParentId).filter(Objects::nonNull)
                    .filter(id -> !clients.containsKey(id)).forEach(parents::add);
            if (!parents.isEmpty()) {
                clientRepository.findAllById(parents).forEach(c -> clients.put(c.getId(), c));
            }
        }
        Map<String, String> folders = new HashMap<>();
        Set<String> wantedFolders = new HashSet<>();
        projectFolderIds.stream().filter(Objects::nonNull).forEach(wantedFolders::add);
        if (!wantedFolders.isEmpty()) {
            for (ProjectFolder folder : projectFolderRepository.findAllById(wantedFolders)) {
                if (Objects.equals(workspaceId, folder.getWorkspaceId())) {
                    folders.put(folder.getId(), folder.getName());
                }
            }
        }
        return new Resolver(clients, folders);
    }

    public static final class Resolver {
        private final Map<Integer, Client> clients;
        private final Map<String, String> folders;

        private Resolver(Map<Integer, Client> clients, Map<String, String> folders) {
            this.clients = clients;
            this.folders = folders;
        }

        public Path of(Integer clientId, String projectFolderId) {
            Client client = clientId != null ? clients.get(clientId) : null;
            String clientName = client != null ? client.getName() : null;
            String brandName = clientName;
            String projectName = null;
            if (client != null && client.getParentId() != null) {
                Client brand = clients.get(client.getParentId());
                brandName = brand != null ? brand.getName() : null;
                projectName = clientName;
            }
            String folderName = projectFolderId != null ? folders.get(projectFolderId) : null;
            return new Path(clientId, clientName, brandName, projectName, projectFolderId, folderName);
        }
    }
}
