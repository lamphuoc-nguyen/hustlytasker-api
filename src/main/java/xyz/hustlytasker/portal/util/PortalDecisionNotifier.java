package xyz.hustlytasker.portal.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.portal.event.PortalDecisionNotificationEvent;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskManagerResolver;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Spec v2 §11 — a client's portal decision tells the task's editor and its managers (§3 via {@link TaskManagerResolver}: the
 * assigner while still an active member, otherwise every OWNER/ADMIN), each person once, with the task to open. Replaces the
 * portal's old in-transaction {@code saveAndFlush}: a notification write that failed there had already marked the client's
 * decision rollback-only, so the try/catch around it could not save it (§15).
 *
 * <p>The actor is the client — not a {@code User} — so nobody is excluded as "the person who did it". VX-E18: the agency can
 * switch "Client feedback received" off for in-app.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PortalDecisionNotifier {

    private final ApplicationEventPublisher eventPublisher;
    private final NotificationRepository notificationRepository;
    private final TaskManagerResolver taskManagerResolver;
    private final AgencyNotificationDefaults agencyNotificationDefaults;

    /** Publishes only; the notices are written after the decision commits. Never throws into the decision. */
    public void notifyStaff(Task task, String title, String body) {
        eventPublisher.publishEvent(new PortalDecisionNotificationEvent(task.getId(), task.getWorkspaceId(),
                task.getProfileId(), task.getAssigneeId(), task.getAssignedById(), title, body));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onDecision(PortalDecisionNotificationEvent event) {
        try {
            if (!agencyNotificationDefaults.allows(event.profileId(),
                    AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED, AgencyNotificationChannel.IN_APP)) {
                return;
            }
            List<Notification> notices = recipients(event).stream()
                    .map(userId -> Notification.builder()
                            .userId(userId)
                            .type(NotificationType.TASK_STATUS_CHANGED)
                            .taskId(event.taskId())
                            .title(event.title())
                            .body(event.body())
                            .actorId(null)
                            .build())
                    .toList();
            if (!notices.isEmpty()) {
                notificationRepository.saveAll(notices);
            }
        } catch (Exception e) {
            log.error("Portal decision: could not notify staff of taskId={}", event.taskId(), e);
        }
    }

    /** Editor first, then managers; a person who is both (an admin editing their own task) gets one notice. */
    private Set<String> recipients(PortalDecisionNotificationEvent event) {
        Set<String> recipients = new LinkedHashSet<>();
        if (event.assigneeId() != null) {
            recipients.add(event.assigneeId());
        }
        recipients.addAll(taskManagerResolver.managersOf(event.workspaceId(), event.assignedById()));
        return recipients;
    }
}
