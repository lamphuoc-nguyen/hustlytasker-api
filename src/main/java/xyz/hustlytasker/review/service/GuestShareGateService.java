package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.ShareContentResponse;
import xyz.hustlytasker.review.entity.ShareLink;

/**
 * F08 B2/B3/B5 — the gate a guest passes through before anything else on {@code /r/[slug]}. Two
 * different call shapes on purpose:
 *
 * <ul>
 *   <li>{@link #resolveGate(String, String)} — for the page-load endpoint (B6, not yet built). Returns
 *       a {@link GateResult} instead of throwing, because not_found/revoked/expired/password-required
 *       are all normal page states with their own screen, not error conditions.</li>
 *   <li>{@link #requireShare(String, String)} — for every write endpoint (comment, decision). Throws,
 *       because a write request hitting a dead/expired/locked link is a real error response, not a
 *       screen to render.</li>
 * </ul>
 *
 * Both share the same not_found/revoked merge (see {@code ErrorCode.SHARE_UNAVAILABLE} javadoc, F08
 * checklist §5.6(a)) — msg#5 of the diagram is a security rule, not a UX choice.
 */
public interface GuestShareGateService {

    GateResult resolveGate(String slug, String unlockToken);

    /** Throws {@code AppException} — see class javadoc. Returns the live {@link ShareLink} on success. */
    ShareLink requireShare(String slug, String unlockToken);

    /** @return the raw bearer token (only chance the caller gets to see it — only its sha256 is stored). */
    /** OC B5: {@code ipAddress} để rate limit theo (slug, IP) + trần chung theo slug/IP — xem {@code RateLimitService.isShareUnlockAllowed}. */
    String unlock(String slug, String rawPassword, String ipAddress);

    /**
     * F08 B6 — the board behind the gate: which assets this link exposes and which versions of each.
     *
     * <p>Throws (via {@link #requireShare}) rather than returning a gate state: {@link #resolveGate}
     * is the endpoint that renders the four screens, and this one runs only after that gate said OK.
     * Splitting them is the checklist's own shape — B2 is gate-only, B6 is content.
     */
    ShareContentResponse getContent(String slug, String unlockToken);

    enum GateStatus {
        UNAVAILABLE,
        EXPIRED,
        PASSWORD_REQUIRED,
        OK
    }

    record GateResult(GateStatus status, ShareLink shareLink) {
    }
}
