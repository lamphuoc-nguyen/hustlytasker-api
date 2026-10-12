package xyz.hustlytasker.review.contact;

import java.util.Collection;
import java.util.Optional;

/**
 * W5-C — a personal invite link landing on the task's client link (spec R5: the client only ever sees what was SENT).
 */
public interface ContactShareAccess {

    /**
     * The task's client link (its CLIENT_BOARD) as the {@code /r/} gate would open it right now — not revoked, not
     * expired, workspace live, brand password rule satisfied — and a NEW guest session on it for this contact: their
     * name, their email (counted as verified: the agency entered it; empty string when the contact has none — the
     * column is NOT NULL and an empty email is "no email" everywhere guest emails are read), no PIN. When the link has a
     * password, an unlock token is minted too: the personal link is the agency's own invitation, so the person does not
     * type the password either.
     *
     * @return empty when there is nothing the client may see — never sent, revoked by a new cut, expired, workspace gone
     */
    Optional<ContactLanding> openForContact(String workspaceId, String taskId, String name, String email, String userAgent);

    /**
     * Ends what personal-link opens handed out, now: these guest sessions (their tokens stop working; the rows stay —
     * they author comments and decisions) AND these {@code ShareLinkUnlock} rows (a password link's unlock token stops
     * working — without this the person could still pass the password gate for 24h and act under a typed name). Used
     * when an invite is revoked, its contact archived, or the contact no longer fits the task's brand/project. Unknown,
     * null or already-ended ids are ignored.
     *
     * <p>What it cannot take back: the {@code /r/} slug itself. A client who already landed knows it, and on a link
     * WITHOUT a password anyone holding the slug may still type a name and act. Cutting that off means revoking or
     * rotating the task's client link (staff action) — for the FE: offer it next to "revoke invite" / "archive contact".
     */
    void endAccess(Collection<String> guestSessionIds, Collection<String> shareLinkUnlockIds);

    /**
     * What the FE needs to land on {@code /r/{slug}} exactly like after the typed-name identity step: the session's
     * bearer token (the only time it is visible) and, for a password link, the unlock token. {@code shareLinkUnlockId}:
     * the unlock row minted for this open (null without a password), kept by the caller so {@link #endAccess} can end it.
     */
    record ContactLanding(String slug, String guestToken, String unlockToken, String guestSessionId, String name,
                          String email, String shareLinkUnlockId) {
    }
}
