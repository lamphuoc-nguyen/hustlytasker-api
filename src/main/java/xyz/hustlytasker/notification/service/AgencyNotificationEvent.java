package xyz.hustlytasker.notification.service;

import java.util.Set;

/**
 * VX-E18 — the work events of the agency notification matrix, grouped the way people think about them, each with the
 * channels that actually send something for it today. A channel not listed has no send behind it: the matrix shows it
 * greyed, and it can't be switched (switching it would promise something that doesn't happen).
 */
public enum AgencyNotificationEvent {
    TASK_ASSIGNED(Set.of(AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL)),
    INTERNAL_REVIEW_REQUESTED(Set.of(AgencyNotificationChannel.IN_APP)),
    INTERNAL_CHANGES_REQUESTED(Set.of()),
    CLIENT_APPROVAL_REQUESTED(Set.of()),
    CLIENT_FEEDBACK_RECEIVED(Set.of(AgencyNotificationChannel.IN_APP)),
    TASK_COMPLETED(Set.of(AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL));

    private final Set<AgencyNotificationChannel> supported;

    AgencyNotificationEvent(Set<AgencyNotificationChannel> supported) {
        this.supported = supported;
    }

    public boolean supports(AgencyNotificationChannel channel) {
        return supported.contains(channel);
    }
}
