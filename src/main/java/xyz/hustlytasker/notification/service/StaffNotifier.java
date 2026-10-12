package xyz.hustlytasker.notification.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Status automation v2 §11 + §15 (W5-A) — THE path every staff notice of a task takes (task, review and portal senders all
 * end here), so the four general rules of §11 hold everywhere without each sender re-implementing them:
 * <ul>
 *   <li><b>11-G1</b> — nobody is told about their own action: a notice whose {@code userId} is its {@code actorId} is
 *       dropped here, whatever the caller passed.</li>
 *   <li><b>11-G2</b> — one notice per person per event: callers hand ALL the notices of one action to ONE {@link #send};
 *       the first notice for a person wins (put the most specific first).</li>
 *   <li><b>11-G3</b> — a notice that fails never breaks the action: rows are written AFTER the caller's transaction
 *       committed (at once when there is none), each recipient in a transaction of their own; a failure is logged and the
 *       others still get theirs.</li>
 *   <li><b>Email</b> goes through {@link NotificationEmailGate} (preferences, digest, quiet hours) only when the notice
 *       asks for it and the agency matrix (VX-E18, {@link StaffNotice#matrixEvent}) allows it; a notice whose in-app
 *       cell is off but email cell on is written archived + read, for the email alone.</li>
 * </ul>
 * Texts are rendered by the caller (English, Vietnam time — 11-G4, {@link StaffNoticeText}).
 */
public interface StaffNotifier {

    /**
     * Queue the notices of ONE action; they are written once the caller's transaction commits. Call it as the LAST step
     * of the action: the event registry row is a JPA insert that a later {@code clearAutomatically} bulk update would
     * throw away unflushed (F17-1). Never throws for a bad notice; nulls are ignored.
     */
    void send(Collection<StaffNotice> notices);

    /** Recipients minus the actor (11-G1), order kept, duplicates and nulls removed. */
    static List<String> without(Collection<String> recipients, String actorUserId) {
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

    /** The notices of one action, delivered after it committed. Plain data: the event registry stores it as JSON. */
    record StaffNoticesEvent(List<StaffNotice> notices) {
    }
}
