package xyz.hustlytasker.portal.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.notification.service.StaffNotifier;
import xyz.hustlytasker.portal.event.PortalDecisionNotificationEvent;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusNotices;

import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Spec v2 §11 (11-8 / 11-9) — a client's portal decision tells the task's editor and its managers (§3 via
 * {@link TaskManagerResolver}: the Manager while still an active OWNER/ADMIN, then the assigner while still an active member, otherwise every OWNER/ADMIN), each person once
 * (11-G2), with the task to open. Replaces the portal's old in-transaction {@code saveAndFlush}: a notification write that
 * failed there had already marked the client's decision rollback-only, so the try/catch around it could not save it (§15).
 *
 * <p>W5-A: the rows go through the ONE staff-notice path ({@link StaffNotifier}); texts are English, written after commit
 * from the decision's facts. The actor is the client — not a {@code User} — so nobody is excluded as "the person who did
 * it". VX-E18: the agency's "Client feedback received" row decides.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PortalDecisionNotifier {

    private final ApplicationEventPublisher eventPublisher;
    private final TaskManagerResolver taskManagerResolver;
    private final StaffNotifier staffNotifier;
    // The cut the client saw: the newest live output's head (the portal approves a task, not one file).
    private final ReviewAssetRepository reviewAssetRepository;
    private final ReviewVersionRepository reviewVersionRepository;
    private final Clock clock;

    /** The decision's facts, as the portal saw them; who the client was comes from the link. */
    public record Decision(PortalDecisionNotificationEvent.Decision decision, String shareLinkId, Integer clientId,
                           String clientName, String notifyEmail, String fromStatus, String toStatus, boolean moved,
                           boolean taskClosed) {
    }

    /**
     * Publishes the decision (in the caller's transaction, after its state changed); the notices are written after it
     * commits. Never throws into the decision.
     */
    public void decided(Task task, Decision d) {
        try {
            eventPublisher.publishEvent(new PortalDecisionNotificationEvent(task.getId(), task.getWorkspaceId(),
                    task.getProfileId(), task.getAssigneeId(), task.getAssignedById(), task.getManagerId(), task.getTitle(),
                    d.decision(), d.shareLinkId(), d.clientId(), d.clientName(), d.notifyEmail(), d.fromStatus(), d.toStatus(),
                    d.moved(), d.taskClosed(), clock.instant()));
        } catch (RuntimeException e) {
            log.error("Portal decision: could not publish the decision of taskId={}", task.getId(), e);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onDecision(PortalDecisionNotificationEvent event) {
        try {
            String title;
            String body;
            NotificationType type;
            String client = event.clientName() == null || event.clientName().isBlank() ? "The client" : event.clientName();
            String taskName = StaffNoticeText.quoted(event.taskTitle());
            String cut = cutLabel(event);
            if (event.decision() == PortalDecisionNotificationEvent.Decision.APPROVED) {
                // 11-9 / §9.5: the approval never completes the task — the manager confirms Completed.
                type = NotificationType.VIDEO_REVIEW_APPROVED;
                title = "The client approved " + (cut == null ? "the task" : cut);
                body = client + " approved " + (cut == null ? "" : cut + " of ") + taskName
                        + " in the client portal. Open the task to mark it Completed.";
            } else {
                type = NotificationType.VIDEO_CHANGES_REQUESTED;
                title = "The client requested changes" + (cut == null ? "" : " to " + cut);
                body = client + " requested changes to " + (cut == null ? "" : cut + " of ") + taskName
                        + " in the client portal."
                        + (event.moved() ? " The task moved to " + TaskStatusNotices.staffLabel(event.toStatus()) + "."
                        : event.taskClosed() ? " The task is closed, so its status and pay stay as they are."
                        : " The task status did not change.");
            }
            staffNotifier.send(recipients(event).stream()
                    .map(userId -> StaffNotice.builder()
                            .userId(userId)
                            .type(type)
                            .title(title)
                            .body(body)
                            .taskId(event.taskId())
                            .actorId(null)
                            .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED)
                            .profileId(event.profileId())
                            .build())
                    .toList());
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
        recipients.addAll(taskManagerResolver.managersOf(event.workspaceId(), event.managerId(), event.assignedById()));
        return recipients;
    }

    /** "v3" of the task's newest live output, or null when the task has no cut in review (a document, a link). */
    private String cutLabel(PortalDecisionNotificationEvent event) {
        List<ReviewAsset> outputs = reviewAssetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(
                List.of(event.workspaceId()), List.of(event.taskId()));
        return outputs.stream()
                .filter(a -> a.getCurrentVersionId() != null)
                .max(Comparator.comparing(ReviewAsset::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .flatMap(a -> reviewVersionRepository.findById(a.getCurrentVersionId()))
                .map(ReviewVersion::getVersionNumber)
                .map(n -> "v" + n)
                .orElse(null);
    }
}
