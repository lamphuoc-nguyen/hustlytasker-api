package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * W5-C — what the FE page {@code /r/i/{token}} gets when a personal link is opened.
 * <ul>
 *   <li>{@code READY}: land on {@code /r/{slug}} as this person — store {@link #guestToken} (header {@code X-Guest-Token})
 *       and, for a password link, {@link #unlockToken} ({@code X-Share-Unlock-Token}), exactly as after the typed-name
 *       identity step ({@code POST /api/v1/review/share/{slug}/identity}).</li>
 *   <li>{@code NOTHING_TO_REVIEW}: the task has no live client link (never sent, or revoked by a new cut) — show
 *       "nothing to review yet, we'll message you when it is ready". No slug, no task content (R5).</li>
 * </ul>
 * A revoked invite or archived contact never reaches this body: 404 · 1591, no detail.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientInviteLandingResponse {

    public enum Status { READY, NOTHING_TO_REVIEW }

    private Status status;
    /** READY only. */
    private String slug;
    /** READY only — the guest session's bearer token, shown this once. */
    private String guestToken;
    /** READY + password link only. */
    private String unlockToken;
    /** The contact's own name (for "Hi Anna"), both states. */
    private String name;
    /** READY only: the session's email (null when the contact has none). */
    private String email;
    /** Who invited them (the agency), both states — not task content. */
    private String agencyName;
    private String agencyLogoUrl;
}
