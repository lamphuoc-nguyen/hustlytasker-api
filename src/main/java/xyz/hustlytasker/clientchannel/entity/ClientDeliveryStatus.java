package xyz.hustlytasker.clientchannel.entity;

/** W5-C — what happened to one (event, person, channel). See V73 for the meaning of each value. */
public enum ClientDeliveryStatus {
    /** Claimed; the channel is being called. Left behind only if the process died mid-send (never retried). */
    PENDING,
    /** Handed to the real provider (Resend / Meta / Slack) and accepted. */
    SENT,
    /** The channel is mocked (local, test, or WhatsApp before keys): logged, nothing left the server. */
    MOCKED,
    /** The provider refused or could not be reached; the error is recorded, the caller never sees it. */
    FAILED,
    /** The channel cannot carry this message (no template, no unsubscribe link, not configured). */
    SKIPPED
}
