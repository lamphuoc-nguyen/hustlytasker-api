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

    @Modifying
    @Query("UPDATE Session s SET s.revokedAt = :now WHERE s.id = :sessionId AND s.revokedAt IS NULL")
    void revokeSessionById(@Param("sessionId") String sessionId, @Param("now") LocalDateTime now);
}
