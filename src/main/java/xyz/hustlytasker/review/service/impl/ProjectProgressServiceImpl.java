package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.review.dto.response.ProjectProgressResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.ProjectProgressService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** VX-E10. One read of the project's tasks, their live outputs and those outputs' current versions. */
@Service
@RequiredArgsConstructor
public class ProjectProgressServiceImpl implements ProjectProgressService {

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final ClientRepository clientRepository;
    private final TaskRepository taskRepository;
    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;

    @Override
    @Transactional(readOnly = true)
    public ProjectProgressResponse progress(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        List<Integer> scope = clientScope(workspaceId, clientId);
        if (scope.isEmpty()) {
            // Unknown or someone else's project: the same empty answer, so the endpoint can't probe client ids.
            return new ProjectProgressResponse(0, 0, 0, 0, null, null, List.of());
        }
        // Editor scope: an editor's progress is counted over their own tasks in the project.
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(member -> TaskAccessGuard.isAdmin(member.getRole()))
                .orElse(false);
        List<Task> tasks = taskRepository.findByWorkspaceIdAndIsArchivedFalseAndClientIdIn(workspaceId, scope).stream()
                .filter(t -> !TaskStatusCatalog.CANCELLED_ANY.contains(t.getStatus()))
                .filter(t -> admin || callerUserId.equals(t.getAssigneeId()))
                .toList();
        if (tasks.isEmpty()) {
            return new ProjectProgressResponse(0, 0, 0, 0, null, null, List.of());
        }

        // The automatic period, from the same task list the progress is counted over.
        java.time.LocalDate first = null;
        java.time.LocalDate last = null;
        for (Task task : tasks) {
            if (task.getDeadline() == null) {
                continue;
            }
            // V108: the deadline is a UTC moment; its day is the calendar day in the zone it was set in.
            java.time.LocalDate day = TaskDeadlines.Value.of(task).date();
            if (first == null || day.isBefore(first)) {
                first = day;
            }
            if (last == null || day.isAfter(last)) {
                last = day;
            }
        }

        Map<String, List<ReviewAsset>> outputsByTask = assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(
                        List.of(workspaceId), tasks.stream().map(Task::getId).toList()).stream()
                .collect(Collectors.groupingBy(ReviewAsset::getTaskId));
        Map<String, ReviewVersion> currentById = versionRepository.findAllById(outputsByTask.values().stream()
                        .flatMap(List::stream).map(ReviewAsset::getCurrentVersionId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));

        double done = 0;
        int completed = 0;
        List<ProjectProgressResponse.ParentProgress> parents = new ArrayList<>();
        for (Task task : tasks) {
            if (TaskStatusCatalog.COMPLETED.equals(task.getStatus())) {
                done += 1;
                completed++;
                continue;
            }
            List<ReviewAsset> outputs = outputsByTask.getOrDefault(task.getId(), List.of());
            boolean parent = task.getKind() == TaskKind.PARENT || outputs.size() > 1;
            if (!parent || outputs.isEmpty()) {
                continue;
            }
            int approved = (int) outputs.stream()
                    .map(o -> o.getCurrentVersionId() == null ? null : currentById.get(o.getCurrentVersionId()))
                    .filter(v -> v != null && v.getReviewState() == ReviewState.APPROVED)
                    .count();
            done += (double) approved / outputs.size();
            parents.add(new ProjectProgressResponse.ParentProgress(task.getId(), task.getTitle(), approved, outputs.size()));
        }
        int percent = (int) Math.round(100.0 * done / tasks.size());
        double rounded = Math.round(done * 100.0) / 100.0;
        return new ProjectProgressResponse(percent, rounded, tasks.size(), completed, first, last, parents);
    }

    /** The project page's scope, as the task list reads it: a brand includes its ACTIVE campaigns; a campaign is itself. */
    private List<Integer> clientScope(String workspaceId, Integer clientId) {
        String profileId = workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
        if (profileId == null || clientId == null) {
            return List.of();
        }
        return clientRepository.findByIdAndProfileId(clientId, profileId)
                .map(client -> {
                    List<Integer> ids = new ArrayList<>();
                    ids.add(client.getId());
                    if (client.getParentId() == null) {
                        clientRepository.findByProfileIdAndParentIdAndStatus(profileId, client.getId(), "ACTIVE")
                                .forEach(child -> ids.add(child.getId()));
                    }
                    return ids;
                })
                .orElseGet(List::of);
    }
}
