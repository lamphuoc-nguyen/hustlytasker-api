package xyz.hustlytasker.auth.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.auth.entity.Session;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface SessionRepository extends JpaRepository<Session, String> {

    Optional<Session> findByRefreshTokenHashAndRevokedAtIsNull(String refreshTokenHash);

    // F01-8 reuse detection: tra KHÔNG lọc revokedAt — dùng khi hash không khớp session ACTIVE
    // nào (findByRefreshTokenHashAndRevokedAtIsNullForUpdate rỗng), để phân biệt "token bịa"
    // (không tìm thấy gì, kể cả không lọc) với "token thật đã bị rotate" (tìm thấy nhưng đã
    // revoked — dấu hiệu bị đánh cắp). Không cần lock: chỉ đọc để quyết định có revoke cả
    // family hay không, không mutate qua chính entity này.
    Optional<Session> findByRefreshTokenHash(String refreshTokenHash);

    // PESSIMISTIC_WRITE để tránh race condition: 2 request refresh đồng thời cùng
    // 1 refresh token phải bị serialize, không được cả 2 cùng đọc thấy session
    // "chưa revoke" rồi cùng phát sinh session mới (mất khả năng phát hiện reuse).
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Session s WHERE s.refreshTokenHash = :refreshTokenHash AND s.revokedAt IS NULL")
    Optional<Session> findByRefreshTokenHashAndRevokedAtIsNullForUpdate(@Param("refreshTokenHash") String refreshTokenHash);

    @Modifying
    @Query("UPDATE Session s SET s.revokedAt = :now WHERE s.userId = :userId AND s.revokedAt IS NULL")
    void revokeAllByUserId(@Param("userId") String userId, @Param("now") LocalDateTime now);

    /**
     * r3-final (review of QA VQ-08/VQ-09) — the impersonation sessions {@code adminId} started. Such a row carries the VICTIM's
     * {@code userId} (the admin only in {@code impersonatorId}), so {@link #revokeAllByUserId} of the admin never reached it:
     * an impersonation outlived the admin's "sign out everywhere", password change/reset and refresh-reuse handling. Every
     * caller of {@code revokeAllByUserId} runs this next to it; the JWT filter then refuses the impersonation access tokens too
     * (their sign-in has no live row).
     */
    @Modifying
    @Query("UPDATE Session s SET s.revokedAt = :now WHERE s.impersonatorId = :adminId AND s.revokedAt IS NULL")
    int revokeImpersonationsStartedBy(@Param("adminId") String adminId, @Param("now") LocalDateTime now);

    @Modifying
    @Query("UPDATE Session s SET s.revokedAt = :now WHERE s.id = :sessionId AND s.revokedAt IS NULL")
    void revokeSessionById(@Param("sessionId") String sessionId, @Param("now") LocalDateTime now);

    // ---- QA VQ-08 — the sign-in ("family", V77) an access token names in its `sid` claim -----------------------------

    /**
     * The JWT filter's per-request check: the sign-in still has a live (not revoked, not expired) row. Rotation revokes the
     * old row and inserts the new one in one transaction, so a family is never seen without its live row in between.
     * Partial index {@code Session_familyId_live_idx}.
     */
    boolean existsByFamilyIdAndRevokedAtIsNullAndExpiresAtAfter(String familyId, LocalDateTime now);

    /** The live row of a sign-in (one at a time; newest first in case a race ever left two). */
    Optional<Session> findFirstByFamilyIdAndRevokedAtIsNullOrderByCreatedAtDesc(String familyId);

    /** Logout / revert: ends the whole sign-in, whichever of its rows the caller happened to hold. */
    @Modifying
    @Query("UPDATE Session s SET s.revokedAt = :now WHERE s.familyId = :familyId AND s.revokedAt IS NULL")
    int revokeFamily(@Param("familyId") String familyId, @Param("now") LocalDateTime now);

    /** Same, for a family named by an access token: only ever one of the caller's own sign-ins. */
    @Modifying
    @Query("UPDATE Session s SET s.revokedAt = :now WHERE s.familyId = :familyId AND s.userId = :userId AND s.revokedAt IS NULL")
    int revokeFamilyOfUser(@Param("familyId") String familyId, @Param("userId") String userId, @Param("now") LocalDateTime now);
}
