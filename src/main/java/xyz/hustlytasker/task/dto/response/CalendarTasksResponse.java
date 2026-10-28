package xyz.hustlytasker.task.dto.response;

import xyz.hustlytasker.task.entity.TaskKind;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Video review R2 (SPEC.md §3.2) — {@code GET /workspaces/{ws}/calendar/tasks}: the tasks with a deadline inside the caller's
 * VIEW_CALENDAR scope ∩ the project / subfolder viewed. <b>No money field at all</b> — the Calendar never needs one, so it
 * can never leak one. Read-only: a deadline is changed through the task (its own guard), never through this view (P06).
 *
 * @param items     newest deadline first, at most {@code limit}
 * @param truncated more tasks matched than {@code limit}: narrow the window (from/to) or the location
 * @param limit     the cap ({@link #MAX_ITEMS})
 */
public record CalendarTasksResponse(List<Item> items, boolean truncated, int limit) {

    public static final int MAX_ITEMS = 1000;

    /**
     * One calendar entry: identity, status and the deadline it is drawn at. V103: {@code deadline} is the due moment
     * (ISO-8601, Z); an all-day one ({@code deadlineAllDay}) is drawn on {@code deadlineDate}, the date it was set for in
     * {@code deadlineTimeZone}, whatever the viewer's zone. {@code contentLocked} (Start gate, V102): the caller's own task
     * they have not started while the workspace requires Start — the entry is the same, minus the period.
     */
    public record Item(String id, String title, TaskKind kind, String status, java.time.Instant deadline,
                       boolean deadlineAllDay, String deadlineTimeZone, java.time.LocalDate deadlineDate,
                       LocalDateTime completedAt, String assigneeId, String assigneeName, Integer clientId,
                       String projectFolderId, String payrollPeriodId, boolean contentLocked) {
    }
}
