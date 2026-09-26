package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.portal.ClientDownloadAccess;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.util.ClientDownloadRule;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** VX-R02 — {@link ClientDownloadAccess} over {@link ClientDownloadRule}, so both client surfaces read one rule. */
@Service
@RequiredArgsConstructor
public class ClientDownloadAccessImpl implements ClientDownloadAccess {

    private final ClientDownloadRule rule;
    private final ReviewVersionRepository versionRepository;
    private final TaskRepository taskRepository;

    @Override
    @Transactional(readOnly = true)
    public Set<String> downloadableVersions(String workspaceId, Map<String, String> versionIdToTaskId) {
        if (versionIdToTaskId == null || versionIdToTaskId.isEmpty()) {
            return Set.of();
        }
        Map<String, Task> tasks = taskRepository.findAllById(versionIdToTaskId.values().stream()
                        .filter(java.util.Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(Task::getId, Function.identity()));
        Map<String, ReviewVersion> versions = versionRepository.findAllById(versionIdToTaskId.keySet()).stream()
                .collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));

        Set<String> allowed = new HashSet<>();
        versionIdToTaskId.forEach((versionId, taskId) -> {
            Task task = taskId == null ? null : tasks.get(taskId);
            if (task == null) {
                // No task behind it: no agency policy to read, and the portal only ever lists a client's own work.
                return;
            }
            if (rule.forTask(workspaceId, task, versions.get(versionId)) == ClientDownloadRule.Outcome.ALLOWED) {
                allowed.add(versionId);
            }
        });
        return allowed;
    }
}
