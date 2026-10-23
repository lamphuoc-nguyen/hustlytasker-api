package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Files of a project that sits in the Trash stay out of the explorer until the project is restored: the project's own
 * folder, the folders of its tasks, and everything under either. Nothing is deleted or moved (storage still counts
 * them, and Storage's finder still lists them for cleaning up); the explorer just does not show them.
 */
@Component
@RequiredArgsConstructor
public class TrashedProjectFolders {

    private static final String SOFT_DELETED = "SOFT_DELETED";

    private final ClientRepository clientRepository;
    private final TaskRepository taskRepository;

    /** The ids of {@code folders} to hide: those of a trashed project or of one of its tasks, and all their descendants. */
    public Set<String> hiddenIds(List<ReviewFolder> folders) {
        Set<Integer> clientIds = new HashSet<>();
        Set<String> taskIds = new HashSet<>();
        for (ReviewFolder folder : folders) {
            Integer client = parseClientId(folder.getClientId());
            if (client != null) {
                clientIds.add(client);
            }
            if (folder.getTaskId() != null) {
                taskIds.add(folder.getTaskId());
            }
        }
        Set<Integer> trashed = trashedAmong(clientIds);
        Set<String> trashedTasks = trashedTaskIds(taskIds);
        if (trashed.isEmpty() && trashedTasks.isEmpty()) {
            return Set.of();
        }
        Map<String, List<ReviewFolder>> childrenByParent = new HashMap<>();
        for (ReviewFolder folder : folders) {
            if (folder.getParentId() != null) {
                childrenByParent.computeIfAbsent(folder.getParentId(), k -> new java.util.ArrayList<>()).add(folder);
            }
        }
        Set<String> hidden = new HashSet<>();
        java.util.ArrayDeque<ReviewFolder> queue = new java.util.ArrayDeque<>();
        for (ReviewFolder folder : folders) {
            Integer client = parseClientId(folder.getClientId());
            if ((client != null && trashed.contains(client))
                    || (folder.getTaskId() != null && trashedTasks.contains(folder.getTaskId()))) {
                queue.add(folder);
            }
        }
        while (!queue.isEmpty()) {
            ReviewFolder folder = queue.poll();
            if (hidden.add(folder.getId())) {
                queue.addAll(childrenByParent.getOrDefault(folder.getId(), List.of()));
            }
        }
        return hidden;
    }

    /** {@code folders} without the hidden ones. */
    public List<ReviewFolder> visible(List<ReviewFolder> folders) {
        Set<String> hidden = hiddenIds(folders);
        return hidden.isEmpty() ? folders : folders.stream().filter(f -> !hidden.contains(f.getId())).toList();
    }

    /** The ids among {@code taskIds} whose project is in the Trash. */
    public Set<String> trashedTaskIds(Collection<String> taskIds) {
        if (taskIds.isEmpty()) {
            return Set.of();
        }
        List<Task> tasks = taskRepository.findAllById(taskIds);
        Set<Integer> trashed = trashedAmong(tasks.stream().map(Task::getClientId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet()));
        if (trashed.isEmpty()) {
            return Set.of();
        }
        return tasks.stream().filter(t -> t.getClientId() != null && trashed.contains(t.getClientId()))
                .map(Task::getId).collect(Collectors.toSet());
    }

    private Set<Integer> trashedAmong(Collection<Integer> clientIds) {
        if (clientIds.isEmpty()) {
            return Set.of();
        }
        return clientRepository.findAllById(clientIds).stream()
                .filter(c -> SOFT_DELETED.equals(c.getStatus()))
                .map(Client::getId).collect(Collectors.toSet());
    }

    private static Integer parseClientId(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(clientId.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
