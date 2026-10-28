package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.response.CalendarTasksResponse;
import xyz.hustlytasker.task.service.CalendarService;

import java.time.LocalDate;
import java.util.List;

/** Video review R2 (SPEC.md §3.2): the Calendar view's own endpoint — scoped by VIEW_CALENDAR, never any money field. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Calendar API", description = "Video review R2 — task deadlines in the caller's Calendar scope (no money)")
public class CalendarController {

    private final CalendarService calendarService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/calendar/tasks")
    @Operation(summary = "Task deadlines for the Calendar view: the caller's VIEW_CALENDAR scope (Owner: workspace; Supervisor: "
            + "managed projects; Editor: own tasks) ∩ clientId / projectFolderId. OFF or a location outside the grant ⇒ 403 / "
            + "1615. from/to (yyyy-MM-dd, inclusive) bound the deadline; assigneeIds (repeat or comma list) and periodId "
            + "('all' = every period, the default) narrow it. Cancelled/archived left out. At most 1000 rows, newest deadline "
            + "first, `truncated` when more matched. Never carries a money field; read-only. from/to are days of timeZone (IANA, "
            + "default the caller's zone); an all-day deadline counts on the date it was set for.")
    public ResponseEntity<ApiResponse<CalendarTasksResponse>> getCalendarTasks(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer clientId,
            @RequestParam(required = false) String projectFolderId,
            @RequestParam(required = false) List<String> assigneeIds,
            @RequestParam(required = false) String periodId,
            @RequestParam(required = false) String timeZone) {
        return ResponseEntity.ok(ApiResponse.success(calendarService.getCalendarTasks(userId, workspaceId, from, to, clientId,
                projectFolderId, assigneeIds, periodId, timeZone)));
    }
}
