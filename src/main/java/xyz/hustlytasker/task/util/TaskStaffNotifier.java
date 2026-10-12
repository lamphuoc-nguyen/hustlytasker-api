package xyz.hustlytasker.task.util;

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
 * Spec v2 §11 + §15 for the task module's own status moves (Start, Submit, Confirm fix done, the status menu, completion):
 * the task module's door to the ONE staff-notice path, {@link StaffNotifier} (W5-A). Every rule lives there — after
 * commit, each person in their own transaction (11-G3), never the actor (11-G1), one notice per person per {@link #send}
 * (11-G2), email through the gate and the agency matrix ({@link Notice#matrixEvent}). This class only keeps the task
 * module's notice shape, so callers and their tests did not have to change.
 */
@Component
@RequiredArgsConstructor
public class TaskStaffNotifier {

    private final StaffNotifier staffNotifier;

    /**
     * One in-app row for one staff member, plus the email when {@code email} is set. {@code matrixEvent} + {@code profileId}:
     * the agency matrix row that may switch it off (null = always sent). See {@link StaffNotice}.
     */
    @Builder(toBuilder = true)
    public record Notice(String userId, NotificationType type, String title, String body, String taskId,
                         String actorId, boolean email, AgencyNotificationEvent matrixEvent, String profileId) {

        StaffNotice toStaffNotice() {
            return new StaffNotice(userId, type, title, body, taskId, actorId, email, matrixEvent, profileId);
        }
    }

    /** The notices of ONE move; written after it committed. Call it as the last step of the move (F17-1). */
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
