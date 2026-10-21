package xyz.hustlytasker.review.util;

import lombok.Builder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNotifier;

import java.util.Collection;
import java.util.List;

/**
 * Status automation v2 §11 + §15 — how the review module tells staff about an automatic move (a cut is ready or failed,
 * the client link was revoked, the client decided, T1/T2/T3): the review module's door to the ONE staff-notice path,
 * {@link StaffNotifier} (W5-A). The rules live there, for every module alike:
 * <ul>
 *   <li><b>A failed notice never breaks the action</b> (11-G3) — rows are written AFTER the action committed, each
 *       recipient in its own transaction.</li>
 *   <li><b>One notice per person per event</b> (11-G2) — the first notice for a user in one {@link #send} wins; callers
 *       put the most specific notice first.</li>
 *   <li><b>Never the actor</b> (11-G1) — a notice to its own {@code actorId} is dropped.</li>
 *   <li><b>Email through {@code NotificationEmailGate}</b>, and the agency matrix decides switchable notices
 *       ({@link Notice#matrixEvent}); mandatory ones (link revoked, E1/E1b) carry a locked row or none.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class ReviewStaffNotifier {

    private final StaffNotifier staffNotifier;

    /**
     * One in-app row for one staff member, plus the email when {@code email} is set. See {@link StaffNotice} (also for
     * {@code inAppOnly}: the bell only, never in an email digest — UX core-flow BE-FU, set by B3's client comment notice).
     */
    @Builder(toBuilder = true)
    public record Notice(String userId, NotificationType type, String title, String body, String taskId,
                         String actorId, boolean email, AgencyNotificationEvent matrixEvent, String profileId,
                         boolean inAppOnly) {

        StaffNotice toStaffNotice() {
            return new StaffNotice(userId, type, title, body, taskId, actorId, email, matrixEvent, profileId, inAppOnly);
        }
    }

    /**
     * Queue the notices of ONE action; they are written once the caller's transaction commits (immediately when there is
     * none). Call it as the LAST step of the action: the event registry row is a JPA insert, and a later bulk update with
     * {@code clearAutomatically} but no flush would throw it away (F17-1).
     */
    public void send(Collection<Notice> notices) {
        if (notices == null || notices.isEmpty()) {
            return;
        }
        staffNotifier.send(notices.stream().filter(java.util.Objects::nonNull).map(Notice::toStaffNotice).toList());
    }

    /** Recipients minus the actor (§11: nobody is told about what they just did), order kept, duplicates removed. */
    public static List<String> without(Collection<String> recipients, String actorUserId) {
        return StaffNotifier.without(recipients, actorUserId);
    }
}
