package xyz.hustlytasker.clientchannel.api;

/** W5-C — the ways a client can be reached. Web push is not built (deferred since F12); staff channels are elsewhere. */
public enum ClientChannel {
    /** The existing Resend path (and its mock), brand-aware sender, unsubscribe link in every message. */
    EMAIL,
    /** Meta WhatsApp Cloud API, approved templates only — MOCKED until the owner provides keys. */
    WHATSAPP,
    /** The client's own Slack incoming webhook (https://hooks.slack.com/services/... only). */
    SLACK
}
