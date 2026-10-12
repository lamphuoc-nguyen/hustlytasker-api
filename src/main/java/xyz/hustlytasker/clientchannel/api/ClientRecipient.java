package xyz.hustlytasker.clientchannel.api;

import lombok.Builder;

import java.util.EnumSet;
import java.util.Set;

/**
 * W5-C — one person a client message goes to, with the channels it may use. A contact from the directory
 * ({@link ClientRecipientDirectory}) carries every channel the agency enabled and that has an address; a bare
 * {@code /r/} subscriber is {@link #emailOnly}.
 *
 * <p>{@link #slackWebhookUrl()} and {@link #personalLink()} are SECRETS (the webhook posts into the client's Slack, the
 * link opens a review session as this person): {@link #toString()} never prints them, and nothing in this module logs,
 * stores or persists them — the delivery log keys a Slack delivery by the contact id.
 *
 * @param contactId       the directory contact, {@code null} for a bare subscriber
 * @param name            how to greet them ("Hi Anna,"); optional
 * @param email           for {@link ClientChannel#EMAIL}
 * @param phoneE164       for {@link ClientChannel#WHATSAPP}, e.g. {@code +84901234567}
 * @param slackWebhookUrl for {@link ClientChannel#SLACK}, already validated and decrypted
 * @param channels        the channels this person may be reached on; a channel without its address is skipped
 * @param personalLink    their own link ({@code /r/i/{token}}) — wins over {@link ClientMessage#link()}
 * @param unsubscribeUrl  the email's unsubscribe link. REQUIRED for email: a client email without one is not sent
 */
@Builder(toBuilder = true)
public record ClientRecipient(
        String contactId,
        String name,
        String email,
        String phoneE164,
        String slackWebhookUrl,
        Set<ClientChannel> channels,
        String personalLink,
        String unsubscribeUrl
) {

    public ClientRecipient {
        channels = channels == null || channels.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(channels));
    }

    /** A bare {@code /r/} subscriber (GuestSubscription): email only, with its own unsubscribe link. */
    public static ClientRecipient emailOnly(String name, String email, String link, String unsubscribeUrl) {
        return new ClientRecipient(null, name, email, null, null, Set.of(ClientChannel.EMAIL), link, unsubscribeUrl);
    }

    public boolean wants(ClientChannel channel) {
        return channels.contains(channel);
    }

    @Override
    public String toString() {
        return "ClientRecipient[contactId=" + contactId + ", name=" + name + ", email=" + email
                + ", phoneE164=" + (phoneE164 == null ? null : "…" + last4(phoneE164))
                + ", slackWebhook=" + (slackWebhookUrl == null ? "none" : "configured")
                + ", channels=" + channels
                + ", personalLink=" + (personalLink == null ? "none" : "set")
                + ", unsubscribeUrl=" + (unsubscribeUrl == null ? "none" : "set") + "]";
    }

    private static String last4(String value) {
        return value.length() <= 4 ? value : value.substring(value.length() - 4);
    }
}
