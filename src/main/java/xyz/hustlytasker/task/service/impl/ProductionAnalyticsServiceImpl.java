package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.ProductionAnalyticsResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.ReportScope;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scope.ResolvedViewScope;
import xyz.hustlytasker.task.scope.ViewKey;
import xyz.hustlytasker.task.scope.ViewLocation;
import xyz.hustlytasker.task.scope.ViewScopeResolver;
import xyz.hustlytasker.task.service.ProductionAnalyticsService;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ProductionAnalyticsServiceImpl implements ProductionAnalyticsService {

    /** The project board's stage roll-up (lib/task-status.ts READ_STATUS_TO_COLUMN) — one definition of a stage. */
    static final Map<String, String> STAGE_OF = Map.ofEntries(
            Map.entry(TaskStatusCatalog.WAITING_FOR_ASSIGN, "waiting"),
            Map.entry(TaskStatusCatalog.ASSIGNED, "assigned"),
            Map.entry(TaskStatusCatalog.ASSIGNED_LEGACY, "assigned"),
            Map.entry(TaskStatusCatalog.IN_PROGRESS, "inProgress"),
            Map.entry(TaskStatusCatalog.REVISION, "inProgress"),
            Map.entry(TaskStatusCatalog.REVIEW_A2, "review"),
            Map.entry(TaskStatusCatalog.REVIEW_A3, "review"),
            Map.entry(TaskStatusCatalog.REVIEW_A4, "review"),
            Map.entry(TaskStatusCatalog.REVIEW_A5, "clientReview"),
            Map.entry(TaskStatusCatalog.REVIEW_A6, "clientReview"),
            Map.entry(TaskStatusCatalog.REVIEW_A7, "clientReview"),
            Map.entry(TaskStatusCatalog.OVERDUE, "overdue"),
            Map.entry(TaskStatusCatalog.COMPLETED, "completed"));

    private static final List<String> STAGE_ORDER =
            List.of("waiting", "assigned", "inProgress", "review", "clientReview", "overdue", "completed");

    private final TaskRepository taskRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    // Spec v2 §9.6 (W2): "overdue" in the statistics is the D2 flag — switch C3 decides it, like on the task board.
    private final AutomationSwitches automationSwitches;
    // Round B (plan §4.6): the payroll period the figures cover.
    private final PayrollPeriodQuery payrollPeriodQuery;
    // Video review R2 (SPEC.md §3.2): VIEW_ANALYTICS ∩ project/subfolder, applied in SQL (no more load-all + Java filter).
    private final ViewScopeResolver viewScopeResolver;

    @Override
    @Transactional(readOnly = true)
    public ProductionAnalyticsResponse get(String callerUserId, String workspaceId, LocalDate from, LocalDate to,
                                           String assigneeId, Integer clientId, String projectFolderId, String periodId) {
        // Video review R2: member + VIEW_ANALYTICS ∩ location (1615), no longer ADMIN-only.
        ResolvedViewScope view = viewScopeResolver.resolve(callerUserId, workspaceId, ViewKey.ANALYTICS,
                ViewLocation.of(clientId, projectFolderId));
        if (from != null && to != null && from.isAfter(to)) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        // Round B (plan §4.6): one payroll period's tasks (the default period when none is named), after the access check.
        ReportScope scope = payrollPeriodQuery.reportScope(workspaceId, periodId);
        // The scope (a brand's campaigns included, as before), the period and the member asked for — all in SQL (R2, P04).
        List<Task> tasks = taskRepository.findForScopedReport(workspaceId, TaskStatusCatalog.CANCELLED_ANY,
                        scope.wholeWorkspace(), scope.wholeWorkspace() ? "" : scope.periodId(),
                        assigneeId == null, assigneeId == null ? "" : assigneeId,
                        view.anyClient(), view.clientIdsParam(), view.anyOwner(), view.ownUserIdParam(),
                        view.anyFolder(), view.projectFolderIdParam()).stream()
                .filter(t -> inRange(t, from, to))
                .toList();

        // Deadlines are UTC moments (V103): "now" in that frame (TaskDeadlines.now), whatever the server's zone.
        LocalDateTime now = TaskDeadlines.now(clock);
        boolean c3 = automationSwitches.c3(workspaceId);
        Map<String, Integer> pipeline = new LinkedHashMap<>();
        STAGE_ORDER.forEach(stage -> pipeline.put(stage, 0));
        int overdue = 0;
        for (Task t : tasks) {
            pipeline.merge(STAGE_OF.getOrDefault(t.getStatus(), "inProgress"), 1, Integer::sum);
            if (isOverdue(t, now, c3)) {
                overdue++;
            }
        }

        List<Task> completed = tasks.stream().filter(t -> TaskStatusCatalog.COMPLETED.equals(t.getStatus())).toList();
        // VX-E17: on time = completed at or before the due date it had when it was completed (both stamped by the DB
        // trigger on every completing path). A completed task with no due date then — or completed before the stamp
        // existed — is neither on time nor late: it's left out of the rate, never counted against it.
        List<Task> completedDue = completed.stream()
                .filter(t -> t.getDeadlineAtCompletion() != null && t.getCompletedAt() != null).toList();
        // V103: both are UTC moments ("completedAt" from the DB trigger's localtimestamp under TZ=UTC; the due date as stored —
        // an all-day one is the end of its day). Before V103 the due date was Vietnam wall time: on time was judged 7 hours
        // off.
        int onTime = (int) completedDue.stream()
                .filter(t -> !t.getCompletedAt().isAfter(TaskDeadlines.dueAt(t.getDeadlineAtCompletion())))
                .count();

        return new ProductionAnalyticsResponse(
                from, to, tasks.size(), completed.size(), completedDue.size(), onTime,
                pipeline.get("review"), pipeline.get("clientReview"), overdue, pipeline,
                team(tasks, now, c3),
                (int) tasks.stream().filter(t -> t.getAssigneeId() == null && !isDone(t)).count(),
                clock.getZone().getId(),
                scope.periodId(), scope.periodName(), scope.periodStatusName(), scope.periodDefaulted());
    }

    private List<ProductionAnalyticsResponse.Member> team(List<Task> tasks, LocalDateTime now, boolean c3) {
        Map<String, int[]> load = new HashMap<>(); // [open, overdue, completed]
        for (Task t : tasks) {
            if (t.getAssigneeId() == null) {
                continue;
            }
            int[] counts = load.computeIfAbsent(t.getAssigneeId(), id -> new int[3]);
            if (isDone(t)) {
                counts[2]++;
            } else {
                counts[0]++;
                if (isOverdue(t, now, c3)) {
                    counts[1]++;
                }
            }
        }
        Map<String, User> users = userRepository.findAllById(load.keySet()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        List<ProductionAnalyticsResponse.Member> team = new ArrayList<>();
        load.forEach((userId, c) -> {
            User u = users.get(userId);
            String name = u == null ? "Former member"
                    : u.getDisplayName() != null && !u.getDisplayName().isBlank() ? u.getDisplayName() : u.getUsername();
            team.add(new ProductionAnalyticsResponse.Member(userId, name, u == null ? null : u.getAvatarUrl(), c[0], c[1], c[2]));
        });
        // Busiest first — the question this card answers is "who has too much on".
        team.sort(Comparator.comparingInt(ProductionAnalyticsResponse.Member::open).reversed()
                .thenComparing(ProductionAnalyticsResponse.Member::name));
        return team;
    }

    private static boolean isDone(Task t) {
        return TaskStatusCatalog.COMPLETED.equals(t.getStatus());
    }

    /**
     * Spec v2 §9.6 — the same overdue rule as the task's own flag (TaskDeadlines): Quá hạn, or past its due instant while
     * C3 is on for a production task with an editor or a review-group task. The queue (no editor yet) is not "late".
     */
    private static boolean isOverdue(Task t, LocalDateTime now, boolean c3) {
        return TaskDeadlines.isOverdue(t.getStatus(), t.getDeadline(), now, c3);
    }

    /** Due date inside the range; with no due date, created inside it. No range ⇒ every task of the workspace. */
    private static boolean inRange(Task t, LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return true;
        }
        // A completed task's due date was cleared on completion — the one it had then places it in the range.
        LocalDateTime due = t.getDeadline() != null ? t.getDeadline() : t.getDeadlineAtCompletion();
        LocalDate day;
        if (due != null) {
            // V103: a due date is a UTC moment — its day is the calendar day in the zone it was set in (the day an all-day
            // deadline names).
            day = TaskDeadlines.instant(due).atZone(TaskDeadlines.zoneOr(t.getDeadlineTimeZone(), TaskDeadlines.ZONE))
                    .toLocalDate();
        } else if (t.getCreatedAt() != null) {
            day = t.getCreatedAt().toLocalDate(); // the creation stamp keeps its server-day reading
        } else {
            return false;
        }
        return (from == null || !day.isBefore(from)) && (to == null || !day.isAfter(to));
    }
}
