package xyz.hustlytasker.task.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Claimed;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Rule;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Spec v2 §11 last row (W5-B) — what a T5 reminder says and to whom, for a reminder {@link TaskIdleReminderScheduler} has
 * already claimed (its UPDATE committed, so the task really was due and nobody else will send it).
 *
 * <ul>
 *   <li>{@link Rule#MANAGER_REVIEW} (A2/A4/A7), {@link Rule#CLIENT} (A5, to chase the client) and
 *       {@link Rule#CLIENT_ANSWERED} (A5, the client approved or asked for changes): the manager(s), per
 *       {@link TaskManagerResolver} — the Manager while still an active OWNER/ADMIN, then the assigner while still an active member, else every
 *       active OWNER/ADMIN.</li>
 *   <li>{@link Rule#EDITOR_FIX} (A3/A6): the editor, while still a member of the task's workspace (a former member is not
 *       told about a workspace they left).</li>
 * </ul>
 * In-app + email ({@link NotificationActionsService#createInternal} runs the row through the notification email gate, so
 * each person's email, digest and quiet-hours preferences apply). English text (the staff UI language), statuses by their
 * English UI labels, times in Vietnam time. One row per person per claimed entry; each person in a transaction of their
 * own; a failure is logged and the others still go out (§15). A reminder only: nothing here writes the task (T5g).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskIdleReminderNotifier {

    static final String TITLE_REVIEW = "Waiting for your review";
    static final String TITLE_FIX = "Waiting for your fix";
    static final String TITLE_CLIENT = "Waiting for the client";
    static final String TITLE_CLIENT_APPROVED = "Client approved, waiting for you";
    static final String TITLE_CLIENT_CHANGES = "Client requested changes, waiting for you";

    /** The FE's TASK_STATUS_LABELS for the six statuses T5 covers — staff never read the Vietnamese status strings. */
    static final Map<String, String> STATUS_LABELS = Map.of(
            TaskStatusCatalog.REVIEW_A2, "Submitted for review",
            TaskStatusCatalog.REVIEW_A3, "Fixing internal feedback",
            TaskStatusCatalog.REVIEW_A4, "Internal feedback fixed",
            TaskStatusCatalog.REVIEW_A5, "Sent to client",
            TaskStatusCatalog.REVIEW_A6, "Client requested changes",
            TaskStatusCatalog.REVIEW_A7, "Client feedback fixed");

    /** "04 Oct 2026, 14:35" — Vietnam time. */
    private static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH);

    private final NotificationActionsService notificationActionsService;
    private final TaskManagerResolver taskManagerResolver;
    private final WorkspaceMemberRepository workspaceMemberRepository;

    /**
     * The zone {@code "statusChangedAt"} is written in: the database session's, which the app's connection sets to the
     * JVM's (V72 stamps it with {@code localtimestamp}, like every other LocalDateTime column of "Task"). Settable for tests.
     */
    ZoneId stampZone = ZoneId.systemDefault();

    /** Sends the claimed reminder; returns how many rows were written. {@code now} is in {@link #stampZone}. */
    public int remind(Claimed claimed, LocalDateTime now) {
        String body = body(claimed, now);
        String title = title(claimed);
        String metadata = "{\"idleRule\":\"" + claimed.rule().name() + "\",\"days\":" + claimed.days() + "}";
        int written = 0;
        for (String userId : recipients(claimed)) {
            try {
                notificationActionsService.createInternal(CreateNotificationParams.builder()
                        .userId(userId)
                        .type(NotificationType.TASK_IDLE_REMINDER)
                        .taskId(claimed.taskId())
                        .title(title)
                        .body(body)
                        .metadata(metadata)
                        .build());
                written++;
            } catch (RuntimeException e) {
                log.error("[CRON idle] {} reminder to userId={} for taskId={} could not be written",
                        claimed.rule(), userId, claimed.taskId(), e);
            }
        }
        return written;
    }

    /** One per person, in order; the editor only while still a member of the task's workspace. */
    Set<String> recipients(Claimed claimed) {
        Set<String> recipients = new LinkedHashSet<>();
        if (claimed.rule() == Rule.EDITOR_FIX) {
            String editor = claimed.assigneeId();
            if (editor != null && workspaceMemberRepository.existsByUserIdAndWorkspaceId(editor, claimed.workspaceId())) {
                recipients.add(editor);
            } else {
                log.info("[CRON idle] taskId={} waits for an editor who is not a member of its workspace — no reminder",
                        claimed.taskId());
            }
            return recipients;
        }
        List<String> managers = taskManagerResolver.managersOf(claimed.workspaceId(), claimed.managerId(), claimed.assignedById());
        recipients.addAll(managers);
        if (recipients.isEmpty()) {
            log.info("[CRON idle] taskId={} has no active manager to remind", claimed.taskId());
        }
        return recipients;
    }

    static String title(Claimed claimed) {
        return switch (claimed.rule()) {
            case MANAGER_REVIEW -> TITLE_REVIEW;
            case EDITOR_FIX -> TITLE_FIX;
            case CLIENT -> TITLE_CLIENT;
            case CLIENT_ANSWERED -> approved(claimed) ? TITLE_CLIENT_APPROVED : TITLE_CLIENT_CHANGES;
        };
    }

    String body(Claimed claimed, LocalDateTime now) {
        String task = claimed.title() + (claimed.workspaceName() == null ? "" : " (" + claimed.workspaceName() + ")");
        String waited = days(claimed, now) + " (since " + shown(startOf(claimed)) + ")";
        String status = "Status: " + STATUS_LABELS.getOrDefault(claimed.status(), claimed.status()) + ".";
        return switch (claimed.rule()) {
            case MANAGER_REVIEW -> task + " has been waiting for your review for " + waited + ". " + status;
            case EDITOR_FIX -> task + " has been waiting for your fix for " + waited + ". " + status;
            case CLIENT -> task + " has been waiting for the client's review for " + waited
                    + ". You may want to follow up with the client. " + status;
            // Counted from the client's answer (V74), not from the A5 entry: how long it has waited for the manager.
            case CLIENT_ANSWERED -> (approved(claimed)
                    ? "The client approved " + task + ". Open the task to mark it Completed."
                    : "The client requested changes on " + task + ". Open the task to move it on.")
                    + " It has been waiting for you for " + waited + ". " + status;
        };
    }

    /**
     * Whole days waited so far, never fewer than the threshold that made it due: "1 day", "3 days". Counted from when the
     * wait really began — a task already idle when T5 was switched on (V75) is reminded N days after the switch-on, and the
     * text says how long it has really waited.
     */
    private static String days(Claimed claimed, LocalDateTime now) {
        LocalDateTime start = startOf(claimed);
        long waited = start == null || now == null
                ? claimed.days()
                : Math.max(claimed.days(), Duration.between(start, now).toDays());
        return waited == 1 ? "1 day" : waited + " days";
    }

    /** When the wait began (the status entry, or the client's answer), else the value the reminder was counted from. */
    private static LocalDateTime startOf(Claimed claimed) {
        return claimed.waitStartedAt() != null ? claimed.waitStartedAt() : claimed.waitingSince();
    }

    private String shown(LocalDateTime stamp) {
        return stamp.atZone(stampZone).withZoneSameInstant(TaskDeadlines.ZONE).format(SHOWN);
    }

    private static boolean approved(Claimed claimed) {
        return "APPROVED".equals(claimed.clientReview());
    }
}
