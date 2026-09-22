package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.entity.TaskKind;

import java.util.Set;

/**
 * VX-D27 task-list filters beyond status/client. Empty sets mean "any". {@code unassigned} adds tasks nobody holds —
 * alone it means "only unassigned", with assignees it means "these people or nobody".
 */
public record TaskListFilter(Set<String> assigneeIds, boolean unassigned, Set<TaskKind> kinds) {

    public static final TaskListFilter NONE = new TaskListFilter(Set.of(), false, Set.of());

    public TaskListFilter {
        assigneeIds = assigneeIds == null ? Set.of() : Set.copyOf(assigneeIds);
        kinds = kinds == null ? Set.of() : Set.copyOf(kinds);
    }

    public boolean anyAssignee() {
        return assigneeIds.isEmpty() && !unassigned;
    }

    public boolean isEmpty() {
        return anyAssignee() && kinds.isEmpty();
    }
}
