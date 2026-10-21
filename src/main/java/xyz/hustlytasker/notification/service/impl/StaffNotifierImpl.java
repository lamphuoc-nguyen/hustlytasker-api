package xyz.hustlytasker.notification.service.impl;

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
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNotifier;
import xyz.hustlytasker.notification.service.TaskNoticeAudience;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@link StaffNotifier} — see the interface for the four §11 rules. Replaces three copies of the same listener (the task
 * module's, the review module's and the portal's), which each applied a different subset of them.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaffNotifierImpl implements StaffNotifier {

    private final NotificationRepository notificationRepository;
    private final NotificationEmailGate notificationEmailGate;
    private final AgencyNotificationDefaults agencyNotificationDefaults;
    private final ApplicationEventPublisher eventPublisher;
    private final PlatformTransactionManager transactionManager;
    /**
     * UX core-flow D13: who may still be told about a task (answered by the task module). Optional so the tests and helpers
     * that build this path by hand keep their constructor; unset = every notice is delivered, as before.
     */
    private TaskNoticeAudience taskNoticeAudience;

    @Autowired(required = false)
    void setTaskNoticeAudience(TaskNoticeAudience taskNoticeAudience) {
        this.taskNoticeAudience = taskNoticeAudience;
    }

    @Override
    public void send(Collection<StaffNotice> notices) {
        List<StaffNotice> once = once(notices);
        if (!once.isEmpty()) {
            eventPublisher.publishEvent(new StaffNoticesEvent(List.copyOf(once)));
        }
    }

    /** 11-G1 (never the actor) and 11-G2 (the first notice for a person wins), in the caller's order. */
    static List<StaffNotice> once(Collection<StaffNotice> notices) {
        List<StaffNotice> out = new ArrayList<>();
        if (notices == null) {
            return out;
        }
        Set<String> seen = new HashSet<>();
        for (StaffNotice notice : notices) {
            if (notice == null || notice.userId() == null || notice.userId().equals(notice.actorId())) {
                continue;
            }
            if (seen.add(notice.userId())) {
                out.add(notice);
            }
        }
        return out;
    }

    /**
     * AFTER_COMMIT: only once the action is real. Each notice in REQUIRES_NEW transactions of its own, so one failed
     * insert (a deleted user...) rolls back only that recipient's row — one shared transaction would be rollback-only
     * after the first failure. The row commits BEFORE its email is tried, in a second transaction: anything the gate
     * throws (it is @Transactional and would mark a shared transaction rollback-only) then costs the email only, never the
     * in-app row (11-G3). The method-level REQUIRES_NEW is where the event registry marks this listener complete.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onStaffNotices(StaffNoticesEvent event) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        for (StaffNotice notice : event.notices()) {
            Delivery delivery;
            try {
                delivery = tx.execute(status -> write(notice));
            } catch (RuntimeException e) {
                // 11-G3 / §15: log and move on — the action this notice reports on has already committed.
                log.error("Staff notice to userId={} (type={}, taskId={}) could not be written",
                        notice.userId(), notice.type(), notice.taskId(), e);
                continue;
            }
            if (delivery == null || !delivery.mail()) {
                continue;
            }
            try {
                // The row is committed: the gate's claim (an UPDATE by id) sees it from its own transaction.
                tx.executeWithoutResult(status -> notificationEmailGate.maybeSend(delivery.row()));
            } catch (RuntimeException e) {
                log.error("Staff notice email to userId={} (taskId={}) failed — the in-app row is kept",
                        notice.userId(), notice.taskId(), e);
            }
        }
    }

    /** The written row, and whether it also goes by email. */
    private record Delivery(Notification row, boolean mail) {
    }

    /**
     * One recipient's row (null when the agency matrix switched both channels off, or when the person is no longer on the
     * task's folder).
     */
    private Delivery write(StaffNotice notice) {
        // D13, read now (after commit): a person removed from the task's folder or from the agency — they stay on their tasks
        // — or whose account is locked gets no notice of that task from any sender on this path (status moves, reviews,
        // client decisions, client comments, unassigned, claim/return...). Notices without a task are not concerned. The
        // senders that write rows themselves (the deadline sweep, comment action items) ask the same rule (task.util.TaskPeople).
        if (notice.taskId() != null && taskNoticeAudience != null
                && !taskNoticeAudience.mayBeTold(notice.userId(), notice.taskId())) {
            log.info("Staff notice (type={}, taskId={}) not sent to userId={}: no longer an active member of the task's folder",
                    notice.type(), notice.taskId(), notice.userId());
            return null;
        }
        // VX-E18, read now (after commit): an agency switching a cell off acts from the next notice on.
        boolean inApp = allows(notice, AgencyNotificationChannel.IN_APP);
        // BE-FU (CO-19): an in-app-only notice is never emailed — its row is marked so the digest leaves it out too.
        boolean mail = !notice.inAppOnly() && notice.email() && allows(notice, AgencyNotificationChannel.EMAIL);
        if (!inApp && !mail) {
            return null;
        }
        Notification saved = notificationRepository.saveAndFlush(AgencyNotificationDefaults.quietIfInAppOff(
                Notification.builder()
                        .userId(notice.userId())
                        .type(notice.type())
                        .title(notice.title())
                        .body(notice.body())
                        .taskId(notice.taskId())
                        .actorId(notice.actorId())
                        .metadata(notice.inAppOnly() ? NotificationRepository.IN_APP_ONLY_METADATA : null)
                        .build(), inApp));
        return new Delivery(saved, mail);
    }

    private boolean allows(StaffNotice notice, AgencyNotificationChannel channel) {
        return notice.matrixEvent() == null
                || agencyNotificationDefaults.allows(notice.profileId(), notice.matrixEvent(), channel);
    }
}
