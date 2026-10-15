package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.entity.TaskKind;

import java.util.Set;

/**
 * VX-D27 task-list filters beyond status/client. Empty sets mean "any". {@code unassigned} adds tasks nobody holds —
 * alone it means "only unassigned", with assignees it means "these people or nobody".
 *
 * <p>Payroll period round A (KE-HOACH-KY-LUONG §4.4): {@code periodId} narrows to one payroll period (null = any) and
 * {@code withoutPeriod} to the tasks that have none ("Tasks without a period"); {@code withoutPeriod} wins over an id.
 *
 * <p>Video review R1 (V08): {@code projectFolderId} narrows to the tasks filed in one project subfolder (null = any), so a
 * subfolder keeps its scope in List and Kanban — filtered in the database, never over whatever page the browser loaded.
 */
public record TaskListFilter(Set<String> assigneeIds, boolean unassigned, Set<TaskKind> kinds, String periodId,
                             boolean withoutPeriod, String projectFolderId) {

    public static final TaskListFilter NONE = new TaskListFilter(Set.of(), false, Set.of());

    public TaskListFilter {
        assigneeIds = assigneeIds == null ? Set.of() : Set.copyOf(assigneeIds);
        kinds = kinds == null ? Set.of() : Set.copyOf(kinds);
        periodId = withoutPeriod || periodId == null || periodId.isBlank() ? null : periodId.trim();
        projectFolderId = projectFolderId == null || projectFolderId.isBlank() ? null : projectFolderId.trim();
    }

    /** The VX-D27 filters plus a period choice — any subfolder. */
    public TaskListFilter(Set<String> assigneeIds, boolean unassigned, Set<TaskKind> kinds, String periodId,
                          boolean withoutPeriod) {
        this(assigneeIds, unassigned, kinds, periodId, withoutPeriod, null);
    }

    /** The VX-D27 filters alone — any period. */
    public TaskListFilter(Set<String> assigneeIds, boolean unassigned, Set<TaskKind> kinds) {
        this(assigneeIds, unassigned, kinds, null, false, null);
    }

    /** The same filter narrowed to one period ({@code periodId}) or to the tasks without one ({@code withoutPeriod}). */
    public TaskListFilter withPeriod(String periodId, boolean withoutPeriod) {
        return new TaskListFilter(assigneeIds, unassigned, kinds, periodId, withoutPeriod, projectFolderId);
    }

    /** The same filter narrowed to one project subfolder (null or blank = any). */
    public TaskListFilter withProjectFolder(String folderId) {
        return new TaskListFilter(assigneeIds, unassigned, kinds, periodId, withoutPeriod, folderId);
    }

    public boolean anyAssignee() {
        return assigneeIds.isEmpty() && !unassigned;
    }

    public boolean anyPeriod() {
        return periodId == null && !withoutPeriod;
    }

    public boolean anyProjectFolder() {
        return projectFolderId == null;
    }

    public boolean isEmpty() {
        return anyAssignee() && kinds.isEmpty() && anyPeriod() && anyProjectFolder();
    }
}
