package xyz.hustlytasker.notification.service;

import java.util.Set;

/**
 * VX-E18 — the work events of the agency notification matrix, grouped the way people think about them, each with the
 * channels that actually send something for it today. A channel not listed has no send behind it: the matrix shows it
 * greyed, and it can't be switched (switching it would promise something that doesn't happen).
 *
 * <p><b>Status automation v2 §11 (W5-A, 2026-10-04)</b> — every row now lists what its senders really do (all staff notices
 * of a task's work go through {@link StaffNotifier}, which reads this matrix):
 * <ul>
 *   <li>{@link #TASK_STARTED}: the manager hears the editor pressed Start. In-app.</li>
 *   <li>{@link #VERSION_READY}: the uploader hears their cut finished processing (11-1). In-app.</li>
 *   <li>{@link #INTERNAL_REVIEW_REQUESTED}: the manager hears that work waits for internal review — a cut that moved the
 *       task to A2 (11-1), the editor's Submit for review / delivery, a confirmed fix (A4 11-5, A7 11-10). In-app + email.</li>
 *   <li>{@link #INTERNAL_CHANGES_REQUESTED}: the editor hears the internal feedback is closed and waits for their fix (A3,
 *       11-4 / AC6). In-app + email.</li>
 *   <li>{@link #CLIENT_APPROVAL_REQUESTED}: the editor hears the task was sent to the client (11-6). In-app.</li>
 *   <li>{@link #CLIENT_FEEDBACK_RECEIVED}: editor + manager hear the client's Request changes / Approve, on the review
 *       link, the portal or by T2 (11-8, 11-9) — and a comment the client writes on a task in the portal (QA VQ-16,
 *       catalogue [ADD-11] b). In-app (web push is not built).</li>
 *   <li>{@link #TASK_COMPLETED}: the editor's "Congratulations" with the wage (11-11). In-app + email.</li>
 * </ul>
 * <b>Locked rows</b> ({@link #locked()}) are listed so the matrix is complete, but they always send and can never be
 * switched (spec §7.5 and the owner's decisions): a cut that failed processing (AC20: the uploader must upload again),
 * V7's revoked client link, E1/E1b, overdue, the 24h/1h deadline reminders and T5's idle reminders (switch T5 itself
 * decides those). Slack and WhatsApp stay non-existent for staff (client channels are a separate layer).
 *
 * <p>Not in the matrix (always sent, no agency switch): T1's "all videos approved — someone who may send it needs to"
 * (11-7, part of the opt-in switch T1), and the editor's own task bookkeeping (unassigned, restored, "status changed").
 * Rows are stored by name: never rename one, only add.
 */
public enum AgencyNotificationEvent {
    TASK_ASSIGNED(false, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    /** W5-A: "Editor started the task" — the manager. */
    TASK_STARTED(false, AgencyNotificationChannel.IN_APP),
    /** W5-A, 11-1: "Version N is ready for review" — the uploader. */
    VERSION_READY(false, AgencyNotificationChannel.IN_APP),
    INTERNAL_REVIEW_REQUESTED(false, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    INTERNAL_CHANGES_REQUESTED(false, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    CLIENT_APPROVAL_REQUESTED(false, AgencyNotificationChannel.IN_APP),
    CLIENT_FEEDBACK_RECEIVED(false, AgencyNotificationChannel.IN_APP),
    TASK_COMPLETED(false, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    /** W5-A, 11-2 / AC20: a cut failed processing — the uploader must upload it again. Always on. */
    VERSION_FAILED(true, AgencyNotificationChannel.IN_APP),
    /** V7 (§7.5): a new cut revoked the client's link — the manager must re-approve. Always on. */
    CLIENT_LINK_REVOKED(true, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    /** E1/E1b (§9.2): a cut submitted before Start, or while overdue — the manager decides. Always on. */
    SUBMITTED_WITHOUT_START(true, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    /** D1/D2 (§9.6): the deadline passed — editor and manager. Always on (switch C3 decides whether the sweep runs). */
    TASK_OVERDUE(true, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    /** 24h / 1h before the deadline — the editor. Always on (switch C3 decides whether the sweep runs). */
    DEADLINE_REMINDER(true, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL),
    /** T5 (§7.3): a task sat still for N days — listed only; switch T5 and its rows decide (W5-B sends it). Always on. */
    TASK_IDLE_REMINDER(true, AgencyNotificationChannel.IN_APP, AgencyNotificationChannel.EMAIL);

    private final boolean locked;
    private final Set<AgencyNotificationChannel> supported;

    AgencyNotificationEvent(boolean locked, AgencyNotificationChannel... supported) {
        this.locked = locked;
        this.supported = Set.of(supported);
    }

    /** A send exists for this event on {@code channel}. */
    public boolean supports(AgencyNotificationChannel channel) {
        return supported.contains(channel);
    }

    /** Always on: shown in the matrix, never switched. */
    public boolean locked() {
        return locked;
    }

    /** An agency may switch this cell: a send exists and the row is not locked. */
    public boolean switchable(AgencyNotificationChannel channel) {
        return !locked && supports(channel);
    }
}
