package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The Start gate (V102, owner decisions 2026-10-28, QA-OUTPUT/start-gate/CONTRACT.md) — the ONE rule for "may this caller see
 * this task's content yet", reused by every task read path and every content sub-endpoint.
 *
 * <p>The caller is gated for task T when ALL hold:
 * <ol>
 *   <li>T's workspace has the switch {@code requireStartToView} on ({@link AutomationSwitches}, read per request);</li>
 *   <li>the caller is T's assignee;</li>
 *   <li>the caller has no management access to T — not an OWNER/ADMIN of the workspace ({@link TaskAccessGuard#isAdmin},
 *       the role the task guard itself resolved) and not T's Manager as {@link TaskManagerResolver#canBeManager} counts one;</li>
 *   <li>T has not been started: it is in the state the Start button moves from ({@link TaskTransitionGuard#NOT_STARTED}:
 *       Nhận task, and its legacy spelling), and not archived (an archived task cannot be started, so it is never locked).</li>
 * </ol>
 * Everyone else — another editor included — is answered exactly as before: this class never opens anything, it only closes
 * content for the one person above. The marketplace pool (no assignee) is never gated.
 *
 * <p>What a gated caller gets: {@link #lockedView(Task)} / {@link #lockedListItem(Task)} (the whitelist below, with
 * {@code contentLocked = true}) on the task reads, and {@link ErrorCode#TASK_START_REQUIRED_TO_VIEW} (403, 1550) from
 * {@link #requireOpen} on every content endpoint. Start itself stays allowed (it is how the gate opens).
 */
@Component
@RequiredArgsConstructor
public class StartGate {

    private final AutomationSwitches automationSwitches;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final TaskManagerResolver taskManagerResolver;

    /** Conditions 2 and 4: the task side, no database. A null caller or task is never gated. */
    public static boolean awaitsStartBy(String callerUserId, Task task) {
        return task != null && callerUserId != null && callerUserId.equals(task.getAssigneeId())
                && TaskTransitionGuard.NOT_STARTED.contains(task.getStatus())
                && !Boolean.TRUE.equals(task.getIsArchived());
    }

    /**
     * Condition 1 alone: the workspace requires Start before editors see a task. For paths that would otherwise load many
     * tasks just to ask — they skip the work while the switch is off (its default).
     */
    public boolean switchedOn(String workspaceId) {
        return workspaceId != null && automationSwitches.of(workspaceId).requireStartToView();
    }

    /**
     * Whether the caller is gated for {@code task}, with the role the task guard already resolved for them (a null role =
     * not a member: nothing to gate, the guard refuses them anyway).
     */
    public boolean isLocked(String callerUserId, WorkspaceRole callerRole, Task task) {
        if (callerRole == null || !awaitsStartBy(callerUserId, task)) {
            return false;
        }
        if (hasManagementAccess(callerUserId, callerRole, task)) {
            return false;
        }
        return automationSwitches.of(task.getWorkspaceId()).requireStartToView();
    }

    /** {@link #isLocked(String, WorkspaceRole, Task)} for a task loaded through {@link TaskAccessGuard}. */
    public boolean isLocked(TaskAccessGuard.TaskContext ctx, String callerUserId) {
        return ctx != null && isLocked(callerUserId, ctx.callerRole(), ctx.task());
    }

    /** For a path that holds the task but not the caller's role: the role is read only when the task side already matches. */
    public boolean isLocked(String callerUserId, Task task) {
        if (!awaitsStartBy(callerUserId, task) || task.getWorkspaceId() == null) {
            return false;
        }
        WorkspaceRole role = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, task.getWorkspaceId())
                .map(WorkspaceMember::getRole).orElse(null);
        return isLocked(callerUserId, role, task);
    }

    /** 403 / 1550 when the caller is gated for the task (content sub-endpoints). */
    public void requireOpen(TaskAccessGuard.TaskContext ctx, String callerUserId) {
        if (isLocked(ctx, callerUserId)) {
            throw new AppException(ErrorCode.TASK_START_REQUIRED_TO_VIEW);
        }
    }

    /** {@link #requireOpen(TaskAccessGuard.TaskContext, String)} for a path without the caller's role at hand. */
    public void requireOpen(String callerUserId, Task task) {
        if (isLocked(callerUserId, task)) {
            throw new AppException(ErrorCode.TASK_START_REQUIRED_TO_VIEW);
        }
    }

    /**
     * One caller in one workspace, for a page of rows: the switch is read at most once, and only when a row could be gated
     * at all (a management caller, or a page without one of their unstarted tasks, costs no query).
     */
    public Viewer viewer(String callerUserId, String workspaceId, WorkspaceRole callerRole) {
        return new Viewer(callerUserId, workspaceId, callerRole);
    }

    /** The ids among {@code tasks} the caller is gated for (one switch read per workspace at most). */
    public Set<String> lockedIds(String callerUserId, WorkspaceRole callerRole, Collection<Task> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return Set.of();
        }
        java.util.Map<String, Viewer> viewers = new java.util.HashMap<>();
        return tasks.stream()
                .filter(t -> t != null && t.getWorkspaceId() != null)
                .filter(t -> viewers.computeIfAbsent(t.getWorkspaceId(), ws -> viewer(callerUserId, ws, callerRole)).locked(t))
                .map(Task::getId)
                .collect(Collectors.toSet());
    }

    /**
     * {@link #lockedIds(String, WorkspaceRole, Collection)} for a path without the caller's role at hand: the role is read
     * once per workspace, and only for a workspace where one of the tasks is the caller's own unstarted task.
     */
    public Set<String> lockedIds(String callerUserId, Collection<Task> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return Set.of();
        }
        java.util.Map<String, Viewer> viewers = new java.util.HashMap<>();
        return tasks.stream()
                .filter(t -> awaitsStartBy(callerUserId, t) && t.getWorkspaceId() != null)
                .filter(t -> viewers.computeIfAbsent(t.getWorkspaceId(), ws -> viewer(callerUserId, ws,
                        workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, ws)
                                .map(WorkspaceMember::getRole).orElse(null))).locked(t))
                .map(Task::getId)
                .collect(Collectors.toSet());
    }

    public final class Viewer {
        private final String callerUserId;
        private final String workspaceId;
        private final WorkspaceRole callerRole;
        private Boolean switchOn;

        private Viewer(String callerUserId, String workspaceId, WorkspaceRole callerRole) {
            this.callerUserId = callerUserId;
            this.workspaceId = workspaceId;
            this.callerRole = callerRole;
        }

        public boolean locked(Task task) {
            if (callerRole == null || !awaitsStartBy(callerUserId, task) || !Objects.equals(workspaceId, task.getWorkspaceId())) {
                return false;
            }
            if (hasManagementAccess(callerUserId, callerRole, task)) {
                return false;
            }
            if (switchOn == null) {
                switchOn = automationSwitches.of(workspaceId).requireStartToView();
            }
            return switchOn;
        }
    }

    /**
     * Condition 3, from the existing access rules — never a role name of its own: the task guard's admin rule
     * ({@link TaskAccessGuard#isAdmin}, OWNER/ADMIN), or being the task's Manager while still one by
     * {@link TaskManagerResolver#canBeManager} (asked only when the caller IS the task's managerId).
     */
    private boolean hasManagementAccess(String callerUserId, WorkspaceRole callerRole, Task task) {
        if (TaskAccessGuard.isAdmin(callerRole)) {
            return true;
        }
        return callerUserId.equals(task.getManagerId())
                && taskManagerResolver.canBeManager(callerUserId, task.getWorkspaceId());
    }

    // ------------------------------------------------------------------------------------------------ the locked shapes

    /**
     * The task as a gated caller gets it (CONTRACT "What a gated caller gets"): identity, title, kind, project ids, deadline,
     * status/stage flags, the people, the times and the version Start needs — built field by field from the entity, so no
     * content field can slip through by being added to {@link TaskResponse} later. Everything else is null/false/empty.
     * The removed-member markers and the overdue flags are added by the callers' usual steps (they only touch these fields).
     */
    public static TaskResponse lockedView(Task task) {
        TaskResponse full = TaskResponse.fromEntity(task);
        return TaskResponse.builder()
                .id(full.getId())
                .workspaceId(full.getWorkspaceId())
                .title(full.getTitle())
                .kind(full.getKind())
                .clientId(full.getClientId())
                .projectFolderId(full.getProjectFolderId())
                .deadline(full.getDeadline())
                .deadlineAllDay(full.isDeadlineAllDay())
                .deadlineTimeZone(full.getDeadlineTimeZone())
                .deadlineDate(full.getDeadlineDate())
                .status(full.getStatus())
                .statusGroup(full.getStatusGroup())
                .pendingPay(full.getPendingPay())
                .overdue(full.isOverdue())
                .deadlinePassed(full.isDeadlinePassed())
                .isArchived(full.getIsArchived())
                .assigneeId(full.getAssigneeId())
                .managerId(full.getManagerId())
                .createdAt(full.getCreatedAt())
                .updatedAt(full.getUpdatedAt())
                .version(full.getVersion())
                .propertySet(java.util.List.of())
                .resourceItems(java.util.List.of())
                .contentLocked(true)
                .build();
    }

    /** The list row a gated caller gets — the same whitelist as {@link #lockedView(Task)}. */
    public static TaskListItemResponse lockedListItem(Task task) {
        TaskListItemResponse full = TaskListItemResponse.fromEntity(task);
        return TaskListItemResponse.builder()
                .id(full.getId())
                .workspaceId(full.getWorkspaceId())
                .title(full.getTitle())
                .kind(full.getKind())
                .clientId(full.getClientId())
                .projectFolderId(full.getProjectFolderId())
                .deadline(full.getDeadline())
                .deadlineAllDay(full.isDeadlineAllDay())
                .deadlineTimeZone(full.getDeadlineTimeZone())
                .deadlineDate(full.getDeadlineDate())
                .status(full.getStatus())
                .statusGroup(full.getStatusGroup())
                .pendingPay(full.getPendingPay())
                .overdue(full.isOverdue())
                .deadlinePassed(full.isDeadlinePassed())
                .isArchived(full.getIsArchived())
                .assigneeId(full.getAssigneeId())
                .managerId(full.getManagerId())
                .createdAt(full.getCreatedAt())
                .updatedAt(full.getUpdatedAt())
                .version(full.getVersion())
                .propertySet(java.util.List.of())
                .resourceItems(java.util.List.of())
                .tags(java.util.List.of())
                .contentLocked(true)
                .build();
    }
}
