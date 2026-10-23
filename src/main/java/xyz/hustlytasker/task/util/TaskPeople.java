package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.notification.service.TaskNoticeAudience;
import xyz.hustlytasker.task.dto.response.RemovedFrom;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * UX core-flow D13 (owner decision, 2026-10-21) — the people on a task after a removal. Removing a member from a folder
 * ({@code WorkspaceServiceImpl.removeMember}, {@code leaveWorkspace}) or from the agency
 * ({@code CrossTeamAccessServiceImpl.removeCrossTeamAccess}, which also deletes every folder row of that agency) deletes the
 * membership rows and leaves the person on their tasks: the owner keeps it that way (no return to the queue), so the record
 * of who worked on a task survives. Two things follow, both read from membership as it is now — never a role table:
 * <ul>
 *   <li><b>The marker</b> ({@link #mark}, {@link #markAll}): a task response says when its assignee or Manager is no
 *       longer a member of the task's folder, where they were removed from (the agency, or only this folder) and their name
 *       — the folder's member list, where the web reads names, no longer has them. Membership only: a locked account still
 *       on the folder is not "removed" (locking is a platform admin's act, not an agency's). No removal date exists (the
 *       rows are hard-deleted), so none is sent.</li>
 *   <li><b>No task notices</b> ({@link #mayBeTold}, {@link #isActiveMember}): a person is told about a task only while an
 *       active member of its folder — a member row and an account that is not LOCKED or CLIENT, the rule
 *       {@link TaskManagerResolver} already applies to managers. The staff-notice path asks it for every notice of a task
 *       (as {@link TaskNoticeAudience}), and so do the senders that write rows themselves.</li>
 * </ul>
 * Who may read a task is unchanged; the marker adds a name and a word to a task the caller may already read, the same
 * name the member list showed every member before the removal. The client portal and the {@code /r/} link never carry a
 * person, so neither carries the marker.
 */
@Component
@RequiredArgsConstructor
public class TaskPeople implements TaskNoticeAudience {

    private final TaskRepository taskRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final UserRepository userRepository;

    /** A removed person: their name (null when the account is gone) and where they were removed from. */
    public record Removed(String name, RemovedFrom from) {
    }

    /** Still on the folder: a member row there and an account that is not LOCKED or CLIENT ({@link TaskManagerResolver}). */
    public boolean isActiveMember(String userId, String workspaceId) {
        return userId != null && workspaceId != null
                && workspaceMemberRepository.existsByUserIdAndWorkspaceId(userId, workspaceId)
                && userRepository.findById(userId).filter(TaskManagerResolver::isActive).isPresent();
    }

    @Override
    public boolean mayBeTold(String userId, String taskId) {
        if (userId == null || taskId == null) {
            return true;
        }
        String workspaceId = taskRepository.findById(taskId).map(Task::getWorkspaceId).orElse(null);
        return workspaceId == null || isActiveMember(userId, workspaceId);
    }

    /**
     * Who among {@code userIds} is no longer a member of the folder {@code workspaceId} — one query for the folder's members;
     * the agency and the names are read only when someone is removed. Nulls are ignored.
     */
    public Map<String, Removed> removedAmong(String workspaceId, Iterable<String> userIds) {
        Set<String> ids = new LinkedHashSet<>();
        userIds.forEach(id -> {
            if (id != null) {
                ids.add(id);
            }
        });
        if (workspaceId == null || ids.isEmpty()) {
            return Map.of();
        }
        workspaceMemberRepository.findByWorkspaceId(workspaceId).stream().map(WorkspaceMember::getUserId).forEach(ids::remove);
        if (ids.isEmpty()) {
            return Map.of();
        }
        String profileId = workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
        Map<String, User> users = userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        Map<String, Removed> removed = new HashMap<>();
        for (String id : ids) {
            boolean onTheTeam = profileId != null && profileAccessRepository.findByUserIdAndProfileId(id, profileId)
                    .map(ProfileAccess::getRole).filter(role -> role.isAtLeast(ProfileRole.USER)).isPresent();
            removed.put(id, new Removed(nameOf(users.get(id)), onTheTeam ? RemovedFrom.FOLDER : RemovedFrom.AGENCY));
        }
        return removed;
    }

    /** One task response: the marker of its assignee and its Manager. Same object back. */
    public TaskResponse mark(TaskResponse res) {
        if (res == null) {
            return null;
        }
        Map<String, Removed> removed = removedAmong(res.getWorkspaceId(), list(res.getAssigneeId(), res.getManagerId()));
        Removed assignee = res.getAssigneeId() == null ? null : removed.get(res.getAssigneeId());
        Removed manager = res.getManagerId() == null ? null : removed.get(res.getManagerId());
        res.setAssigneeRemoved(assignee != null);
        res.setAssigneeRemovedFrom(assignee == null ? null : assignee.from());
        res.setAssigneeRemovedName(assignee == null ? null : assignee.name());
        res.setManagerRemoved(manager != null);
        res.setManagerRemovedFrom(manager == null ? null : manager.from());
        res.setManagerRemovedName(manager == null ? null : manager.name());
        return res;
    }

    /**
     * A list or page of task rows (every list is one folder's; a mixed one is grouped by folder): one member query per folder,
     * none when no row has a person. Same object back, rows updated in place.
     */
    public <T extends Iterable<TaskListItemResponse>> T markAll(T rows) {
        if (rows == null) {
            return null;
        }
        Map<String, List<String>> idsByFolder = new HashMap<>();
        for (TaskListItemResponse row : rows) {
            if (row.getWorkspaceId() != null && (row.getAssigneeId() != null || row.getManagerId() != null)) {
                List<String> ids = idsByFolder.computeIfAbsent(row.getWorkspaceId(), ws -> new ArrayList<>());
                ids.add(row.getAssigneeId());
                ids.add(row.getManagerId());
            }
        }
        Map<String, Map<String, Removed>> removedByFolder = new HashMap<>();
        idsByFolder.forEach((ws, ids) -> removedByFolder.put(ws, removedAmong(ws, ids)));
        for (TaskListItemResponse row : rows) {
            Map<String, Removed> removed = removedByFolder.getOrDefault(row.getWorkspaceId(), Map.of());
            Removed assignee = row.getAssigneeId() == null ? null : removed.get(row.getAssigneeId());
            Removed manager = row.getManagerId() == null ? null : removed.get(row.getManagerId());
            row.setAssigneeRemoved(assignee != null);
            row.setAssigneeRemovedFrom(assignee == null ? null : assignee.from());
            row.setAssigneeRemovedName(assignee == null ? null : assignee.name());
            row.setManagerRemoved(manager != null);
            row.setManagerRemovedFrom(manager == null ? null : manager.from());
            row.setManagerRemovedName(manager == null ? null : manager.name());
        }
        return rows;
    }

    /** Display name, else username — what the member list showed (the web's {@code memberDisplayName}). */
    private static String nameOf(User user) {
        if (user == null) {
            return null;
        }
        return user.getDisplayName() != null && !user.getDisplayName().isBlank() ? user.getDisplayName().strip()
                : user.getUsername();
    }

    private static List<String> list(String a, String b) {
        List<String> out = new ArrayList<>(2);
        out.add(a);
        out.add(b);
        out.removeIf(Objects::isNull);
        return out;
    }
}
