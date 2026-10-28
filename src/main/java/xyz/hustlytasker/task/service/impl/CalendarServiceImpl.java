package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.CalendarTasksResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scope.ResolvedViewScope;
import xyz.hustlytasker.task.scope.ViewKey;
import xyz.hustlytasker.task.scope.ViewLocation;
import xyz.hustlytasker.task.scope.ViewScopeResolver;
import xyz.hustlytasker.task.service.CalendarService;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Video review R2 (SPEC.md §3.2) — the Calendar view. One scoped SQL read (VIEW_CALENDAR ∩ location, P04), capped, with no
 * money in the payload (P05). Cancelled and archived tasks are left out, like the board.
 */
@Service
@RequiredArgsConstructor
public class CalendarServiceImpl implements CalendarService {

    /** "No bound" for the date window: never compared (the any* flag is set), but typed, so the JDBC binding is too. */
    private static final LocalDateTime NO_DATE = LocalDateTime.of(1970, 1, 1, 0, 0);

    private final ViewScopeResolver viewScopeResolver;
    private final TaskRepository taskRepository;
    private final UserRepository userRepository;
    private final PayrollPeriodQuery payrollPeriodQuery;
    // Start gate (V102): the caller's own not-started tasks while the workspace requires Start are flagged contentLocked.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    @Override
    @Transactional(readOnly = true)
    public CalendarTasksResponse getCalendarTasks(String callerUserId, String workspaceId, LocalDate from, LocalDate to,
                                                  Integer clientId, String projectFolderId, Collection<String> assigneeIds,
                                                  String periodId, String timeZone) {
        ResolvedViewScope view = viewScopeResolver.resolve(callerUserId, workspaceId, ViewKey.CALENDAR,
                ViewLocation.of(clientId, projectFolderId));
        if (from != null && to != null && from.isAfter(to)) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        // The Calendar shows every period unless one is named; a named one must be this workspace's (1603), after the
        // access check so a stranger never learns which ids exist.
        String period = null;
        if (periodId != null && !periodId.isBlank() && !PayrollPeriodQuery.ALL_PERIODS.equalsIgnoreCase(periodId.trim())) {
            period = payrollPeriodQuery.reportScope(workspaceId, periodId).periodId();
        }
        // V103: the window is days of the viewer's zone. The SQL bound is widened by a day each side (an all-day deadline is
        // stored as the end of its day in ITS zone, up to ~26 hours from the viewer's), and the exact rule is applied below.
        java.time.ZoneId viewZone = timeZone != null && !timeZone.isBlank()
                ? TaskDeadlines.requireZone(timeZone, "timeZone")
                : TaskDeadlines.zoneOr(userRepository.findById(callerUserId).map(User::getTimeZone).orElse(null),
                        TaskDeadlines.ZONE);
        java.time.Instant windowStart = from == null ? null : from.atStartOfDay(viewZone).toInstant();
        java.time.Instant windowEnd = to == null ? null : to.plusDays(1).atStartOfDay(viewZone).toInstant();
        List<String> assignees = assigneeIds == null ? List.of()
                : assigneeIds.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();

        List<Task> rows = taskRepository.findForCalendar(workspaceId, TaskStatusCatalog.CANCELLED_ANY,
                from == null, from == null ? NO_DATE : TaskDeadlines.utc(windowStart).minusDays(1),
                to == null, to == null ? NO_DATE : TaskDeadlines.utc(windowEnd).plusDays(1),
                assignees.isEmpty(), assignees.isEmpty() ? List.of("") : assignees,
                period == null, period == null ? "" : period,
                view.anyClient(), view.clientIdsParam(), view.anyOwner(), view.ownUserIdParam(),
                view.anyFolder(), view.projectFolderIdParam(),
                PageRequest.of(0, CalendarTasksResponse.MAX_ITEMS + 1));
        rows = rows.stream().filter(t -> inWindow(TaskDeadlines.Value.of(t), from, to, windowStart, windowEnd)).toList();
        boolean truncated = rows.size() > CalendarTasksResponse.MAX_ITEMS;
        List<Task> shown = truncated ? rows.subList(0, CalendarTasksResponse.MAX_ITEMS) : rows;

        Map<String, User> users = userRepository.findAllById(shown.stream().map(Task::getAssigneeId)
                        .filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        java.util.Set<String> locked = startGate == null ? java.util.Set.of() : startGate.lockedIds(callerUserId, shown);
        List<CalendarTasksResponse.Item> items = shown.stream()
                .map(t -> new CalendarTasksResponse.Item(t.getId(), t.getTitle(), t.getKind(), t.getStatus(),
                        TaskDeadlines.instant(t.getDeadline()), Boolean.TRUE.equals(t.getDeadlineAllDay()),
                        TaskDeadlines.Value.of(t).timeZone(), TaskDeadlines.Value.of(t).date(),
                        t.getCompletedAt(), t.getAssigneeId(), nameOf(users.get(t.getAssigneeId())), t.getClientId(),
                        t.getProjectFolderId(), locked.contains(t.getId()) ? null : t.getPayrollPeriodId(),
                        locked.contains(t.getId())))
                .toList();
        return new CalendarTasksResponse(items, truncated, CalendarTasksResponse.MAX_ITEMS);
    }

    /** All-day: the date it was set for, in [from, to]; timed: its moment in [start of from, end of to) of the viewer. */
    private static boolean inWindow(TaskDeadlines.Value deadline, LocalDate from, LocalDate to,
                                    java.time.Instant windowStart, java.time.Instant windowEnd) {
        if (deadline == null) {
            return false;
        }
        if (deadline.allDay()) {
            LocalDate day = deadline.date();
            return (from == null || !day.isBefore(from)) && (to == null || !day.isAfter(to));
        }
        java.time.Instant at = deadline.instant();
        return (windowStart == null || !at.isBefore(windowStart)) && (windowEnd == null || at.isBefore(windowEnd));
    }

    private static String nameOf(User user) {
        if (user == null) {
            return null;
        }
        if (user.getDisplayName() != null && !user.getDisplayName().isBlank()) {
            return user.getDisplayName().trim();
        }
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname().trim();
        }
        return user.getUsername();
    }
}
