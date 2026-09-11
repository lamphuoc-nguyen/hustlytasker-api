package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.entity.GuestSession;

/** F08 B4/B5 — {@code ShareAuthLib.getGuestSession/createGuestSession/resolveGuestForWrite}. */
public interface GuestSessionService {

    /** @return the raw bearer token (only chance the caller gets to see it) paired with the saved row. */
    IdentityResult createGuestSession(String shareLinkId, String name, String email, String userAgent);

    /**
     * The reusable guard every guest write endpoint (comment, decision) calls first — msg#21/#37-38 of
     * the sequence. Either an existing session (via {@code bearerToken}) or enough inline identity
     * ({@code inlineName}+{@code inlineEmail}) to create one on the spot; throws
     * {@code GUEST_IDENTITY_REQUIRED} if neither is present (F08 checklist §5.6(a) — this guard, not an
     * unconditional 401, is what msg#22/#39 actually gate on).
     *
     * <p>When a session is created inline this way, the raw token is deliberately not returned here —
     * callers that need to hand it back to the browser use {@link #createGuestSession} directly instead.
     */
    GuestSession resolveGuestForWrite(String shareLinkId, String bearerToken, String inlineName, String inlineEmail, String userAgent);

    /**
     * RV E1 — tra phiên theo token cho đường ĐỌC: có thì trả, không/hết hạn thì rỗng, KHÔNG tạo mới, không ném. Dùng để
     * đánh dấu {@code mine}/{@code reactedByMe} trên danh sách comment và làm guard "phải có phiên sẵn" của reaction/ảnh.
     */
    java.util.Optional<GuestSession> findGuestByToken(String shareLinkId, String bearerToken);

    record IdentityResult(String rawToken, GuestSession guestSession) {
    }
}
