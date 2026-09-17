package xyz.hustlytasker.user.lookup;

/**
 * OC B2 (OPEN_ITEMS N47-6, Q-OC-2 = c) — hai câu hỏi {@code GET /api/v1/users/{username}} phải hỏi module khác.
 *
 * <p>Vì sao là port: {@code user} bị {@code tenant} (chủ bảng {@code ProfileAccess}) và {@code auth} (chủ
 * {@code RateLimitService}) phụ thuộc, nên {@code user -> tenant}/{@code user -> auth} đóng vòng và ModulithTest đỏ. Cùng
 * khuôn {@code UserAuditPort}: {@code user} khai interface, {@code tenant} implement.
 */
public interface UserLookupGuardPort {

    /** Trần tra username theo NGƯỜI GỌI. {@code false} ⇒ 429. */
    boolean isLookupAllowed(String callerUserId);

    /** Người gọi và người được tra cùng có {@code ProfileAccess} trong ít nhất một profile đang {@code ACTIVE}. */
    boolean sharesAnActiveProfile(String callerUserId, String targetUserId);
}
