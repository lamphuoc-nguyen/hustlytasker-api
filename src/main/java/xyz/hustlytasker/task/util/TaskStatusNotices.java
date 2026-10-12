package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.event.TaskCompletedEvent;
import xyz.hustlytasker.task.event.TaskFixConfirmedEvent;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Spec v2 §11 (W5-A) — the staff notices of the status moments that happen on MORE than one path, written once so every
 * path says the same thing: completion (menu, drag, bulk, MCP, the review page — 11-11), feedback closed (the review
 * button or an admin's move — 11-4), a fix confirmed (Confirm fix done, T3, a document, an admin's move — 11-5 / 11-10),
 * sent to the client (Approve &amp; send, T1, an admin's move into A5 — 11-6), and the generic "status changed".
 *
 * <p>The builders return notices; a caller puts every notice of ONE move into ONE {@link #send} (one per person, 11-G2).
 * Texts are English (owner 2026-10-04) and name statuses by their UI labels ({@link #staffLabel}). The rules of the path
 * itself (after commit, never the actor, the agency matrix, the email gate) are {@code StaffNotifier}'s.
 *
 * <p>Also publishes the task-level events of those moments ({@link TaskCompletedEvent}, {@link TaskFixConfirmedEvent}) for
 * the client messages, in the moving transaction — listeners run after it commits.
 */
@Component
@RequiredArgsConstructor
public class TaskStatusNotices {

    // §11 titles — fixed strings the tests read back.
    public static final String TITLE_COMPLETED = "Task completed";
    public static final String TITLE_FEEDBACK_CLOSED = "Internal feedback is ready to fix";
    public static final String TITLE_FIX_CONFIRMED = "Internal feedback fixed";
    public static final String TITLE_CLIENT_FIX_CONFIRMED = "Client feedback fixed";
    public static final String TITLE_SENT_TO_CLIENT = "Task sent to the client";
    public static final String TITLE_STATUS_CHANGED = "Task status changed";

    /** The English labels of the staff UI ({@code TASK_STATUS_LABELS} of the FE), legacy spellings included. */
    private static final Map<String, String> STAFF_LABELS = Map.ofEntries(
            Map.entry(TaskStatusCatalog.WAITING_FOR_ASSIGN, "Waiting to assign"),
            Map.entry(TaskStatusCatalog.ASSIGNED, "Assigned"),
            Map.entry(TaskStatusCatalog.ASSIGNED_LEGACY, "Assigned"),
            Map.entry(TaskStatusCatalog.IN_PROGRESS, "In progress"),
            Map.entry(TaskStatusCatalog.REVISION, "Revision"),
            Map.entry(TaskStatusCatalog.OVERDUE, "Overdue"),
            Map.entry(TaskStatusCatalog.COMPLETED, "Completed"),
            Map.entry(TaskStatusCatalog.CANCELLED, "Cancelled"),
            Map.entry(TaskStatusCatalog.CANCELLED_LEGACY, "Cancelled"),
            Map.entry(TaskStatusCatalog.REVIEW_A2, "Submitted for review"),
            Map.entry(TaskStatusCatalog.REVIEW_A3, "Fixing internal feedback"),
            Map.entry(TaskStatusCatalog.REVIEW_A4, "Internal feedback fixed"),
            Map.entry(TaskStatusCatalog.REVIEW_A5, "Sent to client"),
            Map.entry(TaskStatusCatalog.REVIEW_A6, "Client requested changes"),
            Map.entry(TaskStatusCatalog.REVIEW_A7, "Client feedback fixed"));

    private final TaskManagerResolver taskManagerResolver;
    private final TaskStaffNotifier taskStaffNotifier;
    private final TaskStatusHistoryRepository taskStatusHistoryRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    /** A status as the staff UI names it — never the Vietnamese status string. */
    public static String staffLabel(String status) {
        return status == null ? "" : STAFF_LABELS.getOrDefault(status, status);
    }

    /** F04-12: what the person who moved the task typed, appended to the editor's notice. */
    public static String notesSuffix(String notes) {
        return notes != null && !notes.isBlank() ? " Note: " + notes.strip() : "";
    }

    /**
     * The editor's pay as agreed: {@code editorAmount} + {@code editorCurrency} for pay agreed in another currency; in dong
     * it is {@code wageVND}, the figure payroll counts (the two are the same number for a dong pay).
     */
    static String agreedWage(Task task) {
        String currency = task.getEditorCurrency();
        if (task.getEditorAmount() != null && currency != null && !currency.isBlank()
                && !"VND".equalsIgnoreCase(currency.trim())) {
            return StaffNoticeText.money(task.getEditorAmount(), currency);
        }
        return StaffNoticeText.vnd(task.getWageVND());
    }

    /** One move's notices, after commit, once per person (11-G2), never the actor (11-G1). */
    public void send(Collection<TaskStaffNotifier.Notice> notices) {
        taskStaffNotifier.send(notices);
    }

    // ================================================================================ the notices

    /**
     * 11-11 — "Chúc mừng, kèm số tiền công": the editor, in-app + email with the wage, on every completion path. The agency
     * matrix row TASK_COMPLETED decides each channel. An admin completing their own task is the actor: not told (11-G1).
     * The wage is the pay as AGREED — {@code editorAmount} in {@code editorCurrency} (V64), what the task detail shows the
     * editor — and the dong figure only for a task without one (W5 review fix: a USD-paid editor was shown a converted
     * dong amount that matched neither the task nor payroll).
     */
    public List<TaskStaffNotifier.Notice> completed(Task task, String workspaceName, String actorUserId, String notes) {
        if (task.getAssigneeId() == null) {
            return List.of();
        }
        String wage = agreedWage(task);
        return List.of(editorNotice(task, actorUserId)
                .type(NotificationType.TASK_STATUS_CHANGED)
                .title(TITLE_COMPLETED)
                .body("Congratulations! " + StaffNoticeText.quoted(task.getTitle())
                        + (workspaceName == null || workspaceName.isBlank() ? "" : " in " + workspaceName)
                        + " was approved as Completed."
                        + (wage == null ? "" : " Your wage for this task: " + wage + ".")
                        + notesSuffix(notes))
                .email(true)
                .matrixEvent(AgencyNotificationEvent.TASK_COMPLETED)
                .build());
    }

    /**
     * 11-4 / AC6 — the manager closed the internal feedback (A2/A4 → A3, by the review page's button or an admin's move):
     * the editor, in-app + email (matrix row INTERNAL_CHANGES_REQUESTED).
     */
    public List<TaskStaffNotifier.Notice> feedbackClosed(Task task, String actorUserId, String notes) {
        if (task.getAssigneeId() == null) {
            return List.of();
        }
        return List.of(editorNotice(task, actorUserId)
                .type(NotificationType.TASK_STATUS_CHANGED)
                .title(TITLE_FEEDBACK_CLOSED)
                .body("The internal feedback on " + StaffNoticeText.quoted(task.getTitle())
                        + " is closed and ready for you. The task moved to " + staffLabel(TaskStatusCatalog.REVIEW_A3)
                        + ": fix the notes, then press Confirm fix done." + notesSuffix(notes))
                .email(true)
                .matrixEvent(AgencyNotificationEvent.INTERNAL_CHANGES_REQUESTED)
                .build());
    }

    /**
     * 11-5 (A3 → A4) / 11-10 (A6 → A7) — a fix was confirmed: the managers (§3), in-app + email (matrix row
     * INTERNAL_REVIEW_REQUESTED). {@code autoVersion} non-null: T3 did it when that cut finished processing.
     */
    public List<TaskStaffNotifier.Notice> fixConfirmed(Task task, String toStatus, String actorUserId,
                                                       Integer autoVersion, boolean auto) {
        boolean clientRound = TaskStatusCatalog.REVIEW_A7.equals(toStatus);
        String who = auto ? null : nameOf(actorUserId);
        String what = clientRound ? "the client's feedback" : "the internal feedback";
        String how = auto
                ? StaffNoticeText.versionTitle(autoVersion) + " of " + StaffNoticeText.quoted(task.getTitle())
                  + " finished processing and was submitted automatically as the fix for " + what + " (T3)."
                : (who == null ? "The editor" : who) + " confirmed " + what + " on "
                  + StaffNoticeText.quoted(task.getTitle()) + " is fixed.";
        String next = clientRound
                ? " The task moved to " + staffLabel(TaskStatusCatalog.REVIEW_A7) + ": review it, then Approve & send it to the client again."
                : " The task moved to " + staffLabel(TaskStatusCatalog.REVIEW_A4) + ": review it, then Approve & send or close a new feedback round.";
        String body = how + next;
        List<TaskStaffNotifier.Notice> notices = new ArrayList<>();
        for (String managerId : TaskStaffNotifier.without(taskManagerResolver.managersOf(task), actorUserId)) {
            notices.add(TaskStaffNotifier.Notice.builder()
                    .userId(managerId)
                    .type(NotificationType.TASK_STATUS_CHANGED)
                    .title(clientRound ? TITLE_CLIENT_FIX_CONFIRMED : TITLE_FIX_CONFIRMED)
                    .body(body)
                    .taskId(task.getId())
                    .actorId(actorUserId)
                    .email(true)
                    .matrixEvent(AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED)
                    .profileId(task.getProfileId())
                    .build());
        }
        return notices;
    }

    /**
     * 11-6 — the task went to the client (Approve &amp; send, T1, an admin's move into A5): the editor, in-app, once per send
     * (matrix row CLIENT_APPROVAL_REQUESTED). The editor who sent it themselves (Extended editor permissions) is the actor.
     */
    public List<TaskStaffNotifier.Notice> sentToClient(Task task, String actorUserId, int cuts, String notes) {
        if (task.getAssigneeId() == null) {
            return List.of();
        }
        return List.of(editorNotice(task, actorUserId)
                .type(NotificationType.TASK_STATUS_CHANGED)
                .title(TITLE_SENT_TO_CLIENT)
                .body(StaffNoticeText.quoted(task.getTitle()) + " was sent to the client for review"
                        + (cuts > 1 ? " (" + cuts + " videos)" : "") + ". The task moved to "
                        + staffLabel(TaskStatusCatalog.REVIEW_A5) + "." + notesSuffix(notes))
                .matrixEvent(AgencyNotificationEvent.CLIENT_APPROVAL_REQUESTED)
                .build());
    }

    /** Any other move someone else made on the editor's task: the editor, in-app, with the task to open. */
    public List<TaskStaffNotifier.Notice> statusChanged(Task task, String newStatus, String actorUserId, String notes) {
        if (task.getAssigneeId() == null) {
            return List.of();
        }
        return List.of(editorNotice(task, actorUserId)
                .type(NotificationType.TASK_STATUS_CHANGED)
                .title(TITLE_STATUS_CHANGED)
                .body(StaffNoticeText.quoted(task.getTitle()) + " moved to " + staffLabel(newStatus) + "."
                        + notesSuffix(notes))
                .build());
    }

    private TaskStaffNotifier.Notice.NoticeBuilder editorNotice(Task task, String actorUserId) {
        return TaskStaffNotifier.Notice.builder()
                .userId(task.getAssigneeId())
                .taskId(task.getId())
                .actorId(actorUserId)
                .profileId(task.getProfileId());
    }

    /** The person's display name, or null when unknown. */
    public String nameOf(String userId) {
        if (userId == null) {
            return null;
        }
        User user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            return null;
        }
        for (String candidate : new String[]{user.getDisplayName(), user.getNickname(), user.getUsername()}) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
    }

    // ================================================================================ the events (W5-D listens)

    /**
     * A completion committed with this transaction — on any path, once. {@code before}: the task as it was (its client mark
     * says whether the client ever saw it); {@code after}: the completed task.
     */
    public void publishCompleted(Task before, Task after, String actorUserId, TaskStatusHistory.Trigger trigger) {
        eventPublisher.publishEvent(new TaskCompletedEvent(after.getWorkspaceId(), after.getId(), before.getStatus(),
                after.getAssigneeId(), actorUserId, exposedToClient(before), trigger, clock.instant()));
    }

    /** A3 → A4 or A6 → A7 committed with this transaction — on any path, once. */
    public void publishFixConfirmed(Task task, String fromStatus, String toStatus, String actorUserId, String assetId,
                                    TaskStatusHistory.Trigger trigger, TaskStatusHistory.SwitchCode switchCode) {
        eventPublisher.publishEvent(new TaskFixConfirmedEvent(task.getWorkspaceId(), task.getId(), fromStatus, toStatus,
                actorUserId, assetId, trigger, switchCode, clock.instant()));
    }

    /**
     * The client was ever shown this task: it carries the client's mark (sent, approved, changes requested), or a move into
     * A5 is on its history (every send writes one — Approve &amp; send, T1, an admin's move).
     */
    public boolean exposedToClient(Task task) {
        if (task.getClientReview() != null) {
            return true;
        }
        return task.getId() != null && taskStatusHistoryRepository.existsByTaskIdAndToStatus(task.getId(),
                TaskStatusCatalog.REVIEW_A5);
    }
}
