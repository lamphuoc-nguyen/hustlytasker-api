package xyz.hustlytasker.review.util;

import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Status automation v2 §11 + §15 — how the review module tells staff about an automatic move (a cut is ready, the
 * client link was revoked, the client decided). Three rules every caller gets for free:
 * <ul>
 *   <li><b>A failed notice never breaks the action.</b> Rows are written AFTER the action committed, each recipient in its
 *       own transaction: a broken recipient (deleted user, mail outage) is logged and skipped, the others still get theirs,
 *       and the READY flip / the client's decision is already safe. Before v2 the uploader's notice was written inside the
 *       READY transaction on purpose, so a notice that could not be saved rolled READY back — §15 says the opposite.</li>
 *   <li><b>One notice per person per event</b> (§11): the first notice for a user wins, later ones for the same user in
 *       the same {@link #send} are dropped. Callers put the most specific notice first.</li>
 *   <li><b>Email goes through {@link NotificationEmailGate}</b> (the user's own preferences still apply). Whether an
 *       agency default allows the notice at all is the caller's decision — some notices are mandatory (§4 of the gap
 *       report: link revoked, E1/E1b), some follow the agency matrix.</li>
 * </ul>
 * The actor is never told about their own action — callers pass recipients without them ({@link #without}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewStaffNotifier {

    private final NotificationRepository notificationRepository;
    private final NotificationEmailGate notificationEmailGate;
    private final ApplicationEventPublisher eventPublisher;
    private final PlatformTransactionManager transactionManager;

    /** One in-app row for one staff member, plus the email when {@code email} is set. */
    @Builder
    public record Notice(String userId, NotificationType type, String title, String body, String taskId,
                         String actorId, boolean email) {
    }

    /** The notices of ONE action, delivered after it committed. */
    public record ReviewStaffNoticesEvent(List<Notice> notices) {
    }

    /**
     * Queue the notices; they are written once the caller's transaction commits (immediately when there is none). Call it
     * as the LAST step of the action: the event registry row is a JPA insert, and a later bulk update with
     * {@code clearAutomatically} but no flush would throw it away (F17-1).
     */
    public void send(Collection<Notice> notices) {
        if (notices == null || notices.isEmpty()) {
            return;
        }
        Set<String> seen = new HashSet<>();
        List<Notice> once = new ArrayList<>();
        for (Notice notice : notices) {
            if (notice != null && notice.userId() != null && seen.add(notice.userId())) {
                once.add(notice);
            }
        }
        if (!once.isEmpty()) {
            eventPublisher.publishEvent(new ReviewStaffNoticesEvent(List.copyOf(once)));
        }
    }

    /** Recipients minus the actor (§11: nobody is told about what they just did), order kept, duplicates removed. */
    public static List<String> without(Collection<String> recipients, String actorUserId) {
        List<String> out = new ArrayList<>();
        if (recipients == null) {
            return out;
        }
        for (String id : recipients) {
            if (id != null && !id.equals(actorUserId) && !out.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    /**
     * AFTER_COMMIT: only once the action is real. Each notice gets a REQUIRES_NEW transaction of its own — the original
     * one is finished, and a failed insert must roll back only that recipient's row (a try/catch inside one shared
     * transaction would not save the others: the first failure marks it rollback-only). The method-level REQUIRES_NEW is
     * the same shape as {@code TaskAdminNotifier}: the event registry marks this listener complete inside it.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onNotices(ReviewStaffNoticesEvent event) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        for (Notice notice : event.notices()) {
            try {
                tx.executeWithoutResult(status -> {
                    // saveAndFlush: the email gate claims the row by id (claimForEmail) — an unflushed row is invisible.
                    Notification saved = notificationRepository.saveAndFlush(Notification.builder()
                            .userId(notice.userId())
                            .type(notice.type())
                            .title(notice.title())
                            .body(notice.body())
                            .taskId(notice.taskId())
                            .actorId(notice.actorId())
                            .build());
                    if (notice.email()) {
                        notificationEmailGate.maybeSend(saved);
                    }
                });
            } catch (RuntimeException e) {
                // §15: log and move on — the action this notice reports on has already committed.
                log.error("Review notice to userId={} (type={}, taskId={}) could not be written",
                        notice.userId(), notice.type(), notice.taskId(), e);
            }
        }
    }
}
