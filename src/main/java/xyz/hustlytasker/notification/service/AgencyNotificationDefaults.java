package xyz.hustlytasker.notification.service;

import xyz.hustlytasker.notification.entity.Notification;

import java.util.List;
import java.util.Map;

/**
 * VX-E18 — an agency's notification defaults, and the one question every send asks. No access checks here — the
 * settings endpoint (tenant) checks who may read and change them; the senders only ask.
 */
public interface AgencyNotificationDefaults {

    /**
     * Should this agency's {@code event} go out on {@code channel}? True unless the agency switched it off (no row =
     * on). A channel with no send behind it answers false; an unknown agency ({@code null}) answers true; a locked event
     * ({@link AgencyNotificationEvent#locked()}) answers true on every channel it supports, whatever is stored.
     */
    boolean allows(String profileId, AgencyNotificationEvent event, AgencyNotificationChannel channel);

    /**
     * For senders whose in-app row also carries the email (the email gate needs the saved row): with in-app off the
     * row is still written, but archived and read — out of the inbox and the unread count.
     */
    static Notification quietIfInAppOff(Notification notification, boolean inApp) {
        if (!inApp) {
            notification.setArchived(true);
            notification.setRead(true);
        }
        return notification;
    }

    List<Cell> matrix(String profileId);

    /** Only switchable cells can change; anything else (no send, a locked row) is refused by the caller's validation. */
    List<Cell> save(String profileId, String userId, Map<AgencyNotificationEvent, Map<AgencyNotificationChannel, Boolean>> changes);

    /**
     * {@code available}: a send exists for this cell (else it's shown greyed and can't change). {@code locked}: the row is
     * always on (a failed cut, V7 revoke, E1/E1b, overdue, deadline and T5 idle reminders) — shown, never switched.
     */
    record Cell(AgencyNotificationEvent event, AgencyNotificationChannel channel, boolean available, boolean enabled,
                boolean locked) {
    }
}
