package xyz.hustlytasker.task.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskDeadlineSweepRepository;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusNotices;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Spec v2 §11 cron rows (W2) — what the deadline sweep tells whom. Called only AFTER the sweep's own transaction committed
 * (the flip and its mark, or the mark alone), so a notice never reports something that rolled back.
 *
 * <ul>
 *   <li><b>D1/E2</b> (production task turned Quá hạn): the editor AND the manager(s) ({@link TaskManagerResolver}). E2 — the
 *       editor never pressed Start — says so, in the words of E1.</li>
 *   <li><b>D2</b> (review group past its deadline, status unchanged): the manager(s); plus the editor while the task waits
 *       on them (A3, A6, Revision — {@link TaskStatusCatalog#WAITING_ON_EDITOR}).</li>
 *   <li><b>Reminders</b>: the editor, 24h ({@code TASK_DEADLINE_APPROACHING}) and 1h ({@code TASK_DEADLINE_IMMINENT}).</li>
 * </ul>
 * In-app + email through {@link NotificationActionsService#createInternal}: the three deadline types bypass digest and quiet
 * hours (NotificationBypassConfig — owner decision kept: §11 lists "App", email stays). §11's general rules: one notice
 * per person per event (the editor's, the more specific one, wins when the editor is also the manager); a failed notice
 * is logged and skipped, each person in a transaction of their own, and never undoes the sweep (§15).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskDeadlineNotifier {

    // English (owner 2026-10-04): statuses by their UI labels. V108: the deadline in EACH recipient's own zone
    // (User.timeZone, Vietnam when unset), labelled — "29 Oct 2026, 18:00 (GMT+7)" — or the date alone for an all-day one.
    static final String TITLE_OVERDUE = "Task overdue";
    static final String TITLE_REVIEW_OVERDUE = "Task overdue (in review)";
    static final String TITLE_REMINDER_EARLY = "Task due soon";
    static final String TITLE_REMINDER_LATE = "Task due in 1 hour";

    private final NotificationActionsService notificationActionsService;
    private final TaskManagerResolver taskManagerResolver;
    private final WorkspaceRepository workspaceRepository;
    private final UserRepository userRepository;
    // UX core-flow D13: an editor removed from the folder or the agency stays on the task but is told nothing about it (the
    // managers already come from TaskManagerResolver, which keeps active members only). Unit tests built with @InjectMocks
    // that do not mock it get null: everyone named is told, as before.
    private final xyz.hustlytasker.task.util.TaskPeople taskPeople;

    /** One person's notice; {@code body} gets the deadline as that person reads it (StaffNoticeText#deadline). */
    record Notice(String userId, NotificationType type, String title, java.util.function.UnaryOperator<String> body,
                  String actorId) {
    }

    /**
     * D1/E2 — {@code fromStatus} is the status the task had before the flip: Nhận task / Đã nhận task is E2 ("hết hạn mà
     * chưa Bắt đầu", §9.2).
     */
    public void productionOverdue(Task task, String fromStatus) {
        boolean neverStarted = !TaskStatusCatalog.IN_PROGRESS.equals(fromStatus);
        String ws = workspaceName(task);
        String taskName = StaffNoticeText.quoted(task.getTitle());
        String overdue = TaskStatusNotices.staffLabel(TaskStatusCatalog.OVERDUE);
        User editor = user(task.getAssigneeId());
        String editorName = editor == null ? "The editor" : nameOf(editor);

        List<Notice> notices = new ArrayList<>();
        if (task.getAssigneeId() != null) {
            notices.add(new Notice(task.getAssigneeId(), NotificationType.TASK_OVERDUE, TITLE_OVERDUE,
                    due -> neverStarted
                            ? "Your task " + taskName + " in " + ws + " passed its deadline (" + due
                              + ") before you pressed Start. The task moved to " + overdue + "."
                            : "Your task " + taskName + " in " + ws + " passed its deadline (" + due
                              + "). The task moved to " + overdue + ".",
                    null));
        }
        java.util.function.UnaryOperator<String> managerBody = due -> neverStarted
                ? editorName + " never pressed Start and " + taskName + " (" + ws + ") passed its deadline (" + due
                  + "). The task moved to " + overdue + "."
                : editorName + " did not submit in time: " + taskName + " (" + ws + ") passed its deadline (" + due
                  + "). The task moved to " + overdue + ".";
        for (String managerId : taskManagerResolver.managersOf(task)) {
            notices.add(new Notice(managerId, NotificationType.TASK_OVERDUE, TITLE_OVERDUE, managerBody, idOf(editor)));
        }
        send(task, notices, "OVERDUE_D1");
    }

    /** D2 — the status stays; only who is late is told (§9.6: a task waiting on the manager is the manager's delay). */
    public void reviewOverdue(Task task) {
        String ws = workspaceName(task);
        String taskName = StaffNoticeText.quoted(task.getTitle());
        String status = TaskStatusNotices.staffLabel(task.getStatus());
        User editor = user(task.getAssigneeId());

        List<Notice> notices = new ArrayList<>();
        if (task.getAssigneeId() != null && TaskStatusCatalog.WAITING_ON_EDITOR.contains(task.getStatus())) {
            notices.add(new Notice(task.getAssigneeId(), NotificationType.TASK_OVERDUE, TITLE_OVERDUE,
                    due -> "Your task " + taskName + " in " + ws + " passed its deadline (" + due
                    + ") and is waiting for your fix (" + status + ").",
                    null));
        }
        String by = editor == null ? "" : " by " + nameOf(editor);
        java.util.function.UnaryOperator<String> managerBody = due -> taskName + by
                + " in " + ws + " passed its deadline (" + due + ") while in " + status
                + ". Its status and pay are unchanged.";
        for (String managerId : taskManagerResolver.managersOf(task)) {
            notices.add(new Notice(managerId, NotificationType.TASK_OVERDUE, TITLE_REVIEW_OVERDUE, managerBody,
                    idOf(editor)));
        }
        send(task, notices, "OVERDUE_D2");
    }

    /** The editor's 24h / 1h reminder. */
    public void reminder(Task task, TaskDeadlines.Reminder reminder) {
        if (task.getAssigneeId() == null) {
            return;
        }
        boolean late = reminder == TaskDeadlines.Reminder.LATE;
        String taskName = StaffNoticeText.quoted(task.getTitle());
        String ws = workspaceName(task);
        java.util.function.UnaryOperator<String> body = due -> "Your task " + taskName + " in " + ws
                + " is due " + due + (late ? " — less than 1 hour left." : ".");
        send(task, List.of(new Notice(task.getAssigneeId(),
                        late ? NotificationType.TASK_DEADLINE_IMMINENT : NotificationType.TASK_DEADLINE_APPROACHING,
                        late ? TITLE_REMINDER_LATE : TITLE_REMINDER_EARLY, body, null)),
                late ? TaskDeadlineSweepRepository.Kind.REMIND_1H.name() : TaskDeadlineSweepRepository.Kind.REMIND_24H.name());
    }

    /** One per person, first notice wins; each one on its own, failures logged (§11, §15). */
    private void send(Task task, List<Notice> notices, String rule) {
        // V108: the deadline as an instant ("2026-10-29T11:00:00Z"), like the API.
        String metadata = "{\"deadlineRule\":\"" + rule + "\",\"deadline\":\"" + TaskDeadlines.instant(task.getDeadline())
                + "\"}";
        TaskDeadlines.Value deadline = TaskDeadlines.Value.of(task);
        Set<String> told = new HashSet<>();
        for (Notice notice : notices) {
            if (notice.userId() == null || !told.add(notice.userId())) {
                continue;
            }
            if (taskPeople != null && task.getWorkspaceId() != null
                    && !taskPeople.isActiveMember(notice.userId(), task.getWorkspaceId())) {
                log.info("[CRON deadline] {} notice for taskId={} not sent to userId={}: no longer an active member of its folder",
                        rule, task.getId(), notice.userId());
                continue;
            }
            try {
                notificationActionsService.createInternal(CreateNotificationParams.builder()
                        .userId(notice.userId())
                        .type(notice.type())
                        .taskId(task.getId())
                        .title(notice.title())
                        .body(notice.body().apply(deadlineFor(deadline, notice.userId())))
                        .actorId(notice.actorId())
                        .metadata(metadata)
                        .build());
            } catch (RuntimeException e) {
                log.error("[CRON deadline] {} notice to userId={} for taskId={} could not be written",
                        rule, notice.userId(), task.getId(), e);
            }
        }
    }

    /** The deadline as {@code userId} reads it: in their zone (User.timeZone), the date alone when all-day. */
    private String deadlineFor(TaskDeadlines.Value deadline, String userId) {
        if (deadline == null) {
            return "";
        }
        User reader = user(userId);
        return StaffNoticeText.deadline(deadline.instant(), deadline.allDay(), deadline.zone(),
                StaffNoticeText.zoneOf(reader == null ? null : reader.getTimeZone()));
    }

    private String workspaceName(Task task) {
        if (task.getWorkspaceId() == null) {
            return "Workspace";
        }
        return workspaceRepository.findById(task.getWorkspaceId()).map(Workspace::getName).orElse("Workspace");
    }

    private User user(String userId) {
        return userId == null ? null : userRepository.findById(userId).orElse(null);
    }

    // Notification.actorId is a FK to User: only a user just loaded may be named.
    private static String idOf(User user) {
        return user == null ? null : user.getId();
    }

    private static String nameOf(User user) {
        for (String candidate : new String[]{user.getDisplayName(), user.getNickname(), user.getUsername()}) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return user.getId();
    }
}
