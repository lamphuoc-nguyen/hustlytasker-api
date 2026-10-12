package xyz.hustlytasker.clientchannel.api;

/**
 * W5-C — every client message of status automation v2 §11 (client rows). The English copy of each lives in
 * {@code clientchannel.content.ClientMessageTexts}; on WhatsApp each kind is one approved template
 * ({@code app.client-channels.whatsapp.templates.<kebab-kind>}).
 */
public enum ClientMessageKind {
    /** "Share -> Invite client": the agency invited this contact to review a task (personal link). */
    INVITE,
    /** The task was sent to the client (manual Approve &amp; send, T1, admin A5 move) — once per person per send. */
    READY_FOR_REVIEW,
    /** The client pressed Request changes (/r/ or portal): confirmation to that client. */
    FEEDBACK_RECEIVED,
    /**
     * T2 variant of {@link #FEEDBACK_RECEIVED}: the client's comments reopened the task when the window closed —
     * "Your notes were sent to the team at …". Needs {@link ClientMessage#at()} (the reopen time).
     */
    FEEDBACK_SENT_TO_TEAM,
    /** The client pressed Approve (/r/ or portal): confirmation to that client. Approval never completes a task. */
    APPROVAL_RECORDED,
    /** The client-round fix was confirmed (A6 -> A7, manual or T3): "Revised, pending final approval" (AC37). */
    REVISED_PENDING_APPROVAL,
    /** The task reached Completed — only when it was ever shown to the client. */
    COMPLETED;

    /** {@code READY_FOR_REVIEW} -> {@code ready-for-review}: the key of this kind's WhatsApp template in the config. */
    public String configKey() {
        return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }
}
