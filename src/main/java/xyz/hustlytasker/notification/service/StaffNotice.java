package xyz.hustlytasker.notification.service;

import lombok.Builder;
import xyz.hustlytasker.notification.entity.NotificationType;

/**
 * Status automation v2 §11 (W5-A) — one in-app notice for one staff member, as {@link StaffNotifier} delivers it.
 *
 * @param userId      who gets it
 * @param type        the bell's type (icon, deep link family)
 * @param title       English, rendered now (the row and the email carry exactly this text)
 * @param body        English; times in Vietnam time ({@link StaffNoticeText#vietnamTime})
 * @param taskId      the task to open — every status-path notice sets it (11-G: deep link)
 * @param actorId     the person whose action this reports; never told about it (11-G1). {@code null} for the system or a
 *                    client (not a {@code User}: {@code Notification.actorId} is a FK to users)
 * @param email       also email it, through {@link NotificationEmailGate} (the person's own preferences still apply)
 * @param matrixEvent the agency matrix row this notice belongs to (VX-E18): a switchable row decides IN_APP and EMAIL; a
 *                    locked row (V7, E1/E1b...) always sends; {@code null} = not in the matrix, always sends
 * @param profileId   the agency whose matrix applies ({@code Task.profileId}); {@code null} = no agency known (allowed)
 * @param inAppOnly   UX core-flow BE-FU (CO-19, owner decision D8 "no email"): the bell only — never emailed, neither at
 *                    once ({@code email} is ignored) nor in a person's hourly/daily digest. The row is written with
 *                    {@code NotificationRepository.IN_APP_ONLY_METADATA}, which the digest query leaves out. Today only
 *                    the client's {@code /r/} comment (B3) sets it; every other notice keeps the digest as before. Never
 *                    null once built: a {@code Boolean} only so that an event the registry stored before this flag existed
 *                    (no such property; Jackson 3 refuses a missing primitive) still reads, as {@code false}.
 */
@Builder(toBuilder = true)
public record StaffNotice(String userId, NotificationType type, String title, String body, String taskId,
                          String actorId, boolean email, AgencyNotificationEvent matrixEvent, String profileId,
                          Boolean inAppOnly) {

    public StaffNotice {
        inAppOnly = Boolean.TRUE.equals(inAppOnly);
    }

    /** Every notice but B3's: the person's digest may carry it (unchanged behaviour). */
    public StaffNotice(String userId, NotificationType type, String title, String body, String taskId, String actorId,
                       boolean email, AgencyNotificationEvent matrixEvent, String profileId) {
        this(userId, type, title, body, taskId, actorId, email, matrixEvent, profileId, false);
    }
}
