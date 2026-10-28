package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.response.CalendarTasksResponse;

import java.time.LocalDate;
import java.util.Collection;

/** Video review R2 (SPEC.md §3.2): the Calendar view's data, scoped by VIEW_CALENDAR ∩ the location, without money. */
public interface CalendarService {

    /**
     * Tasks with a deadline in {@code [from, to]} (both optional, whole days, inclusive) inside the caller's VIEW_CALENDAR scope
     * ∩ {@code clientId} / {@code projectFolderId}; optionally only {@code assigneeIds} and one payroll {@code periodId}.
     * OFF, or a location outside the grant ⇒ 1615. OWN = the caller's own tasks only. At most
     * {@link CalendarTasksResponse#MAX_ITEMS}, with {@code truncated} set when more matched.
     *
     * <p>V103: {@code from}/{@code to} are days of {@code timeZone} (IANA; null = the caller's own zone, Vietnam when unset;
     * unknown = 400). A timed deadline is in the window when its moment falls inside those days; an all-day one when the date
     * it was set for (in its own zone) does.
     */
    CalendarTasksResponse getCalendarTasks(String callerUserId, String workspaceId, LocalDate from, LocalDate to,
                                           Integer clientId, String projectFolderId, Collection<String> assigneeIds,
                                           String periodId, String timeZone);
}
