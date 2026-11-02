package xyz.hustlytasker.clientchannel.api;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * W5-C — "who are this task's client contacts, and how do I reach them?". Declared here, answered by {@code crm} (which
 * owns the contact directory and the invites): {@code review} can ask it without depending on {@code crm} — that edge
 * would close review -> crm -> portal -> review.
 *
 * <p>Every recipient returned carries its PERSONAL link ({@code {portal}/r/i/{token}}), the channels the agency enabled
 * that have an address (email minus an opted-out address), and the email unsubscribe link of that contact.
 */
public interface ClientRecipientDirectory {

    /**
     * The task's LIVE invited contacts: invite not revoked, contact not archived. Empty for an unknown task. Whether the
     * task's client link is live right now does not matter: the personal link always lands on the current link (or on
     * "nothing to review yet").
     */
    List<ClientRecipient> recipientsForTask(String taskId);

    /**
     * The contact behind a review guest session that was opened through a personal link, addressed for the session's
     * task. Empty for a typed-name guest, or when that invite was revoked / the contact archived since.
     */
    Optional<ClientRecipient> recipientForGuestSession(String guestSessionId);

    /**
     * The review guest session was opened through a personal link ({@code /r/i/{token}}) — whatever became of the invite
     * since. Such a session is a contact the agency addresses on its own terms (the contact's channels and email opt-out):
     * the {@code /r/} typed-name machinery (the decision's PIN email, the email subscription) never applies to it.
     */
    boolean isPersonalLinkSession(String guestSessionId);

    /**
     * Every session of the person behind {@code guestSessionId}, that one included. Each opening of a personal link is a
     * new session of the same contact, so "their own comment" has to read across all of them. Just that session for a
     * typed-name guest, who has nothing to tie two sessions together.
     */
    Set<String> sessionsOfSamePerson(String guestSessionId);

    /**
     * {@code email} opted out of client emails from the agency that owns {@code workspaceId} (the contact unsubscribe link,
     * V74 {@code "ClientEmailOptOut"}: per agency profile and address, never undone). Every client email of {@code /r/}
     * (PIN, update, confirmation) honours it too, also once the address is no longer a live contact.
     */
    boolean emailOptedOut(String workspaceId, String email);
}
