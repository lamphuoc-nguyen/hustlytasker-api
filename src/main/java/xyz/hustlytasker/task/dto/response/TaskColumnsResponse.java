package xyz.hustlytasker.task.dto.response;

import xyz.hustlytasker.task.entity.TaskColumnType;

import java.util.List;

/**
 * VX-TASK-COLUMN-MENU-001 — a project's custom columns and every value stored under them, in one read: the task list
 * needs both at once, and two calls would let the page draw a column before it knows what is in it.
 */
public record TaskColumnsResponse(
        List<ColumnView> columns,
        List<ValueView> values
) {

    public record ColumnView(
            String id,
            Integer clientId,
            String name,
            TaskColumnType type,
            /** SELECT only; empty for every other type. */
            List<String> options,
            int sortOrder
    ) {
    }

    /** A value's text is in the fixed shape of its column's type — a number's digits, a date's yyyy-MM-dd, true/false. */
    public record ValueView(String columnId, String taskId, String value) {
    }
}
