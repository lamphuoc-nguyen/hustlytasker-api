package xyz.hustlytasker.mcp.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.mcp.entity.McpAccessToken;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface McpAccessTokenRepository extends JpaRepository<McpAccessToken, String> {

    /** Tra token lúc xác thực mỗi request {@code /api/mcp} (C). Cột unique ⇒ tối đa một hàng. */
    Optional<McpAccessToken> findByTokenHash(String tokenHash);

    /**
     * Đóng dấu lần dùng cuối, nhưng không ghi mỗi request: chỉ khi chưa từng dùng hoặc lần trước cũ hơn {@code before}
     * (D-BG7-5, 5 phút). Transaction riêng — filter chạy ngoài mọi transaction.
     */
    @Transactional
    @Modifying
    @Query("update McpAccessToken t set t.lastUsedAt = :now where t.id = :id and (t.lastUsedAt is null or t.lastUsedAt < :before)")
    int touchLastUsed(@Param("id") String id, @Param("now") LocalDateTime now, @Param("before") LocalDateTime before);

    /** Token còn hiệu lực của một (user, profile) — trần 5 của D-BG7-9. Token hết hạn hoặc đã thu hồi không tính. */
    @Query("select count(t) from McpAccessToken t where t.userId = :userId and t.profileId = :profileId "
            + "and t.revokedAt is null and t.expiresAt > :now")
    long countActive(@Param("userId") String userId, @Param("profileId") String profileId, @Param("now") LocalDateTime now);

    List<McpAccessToken> findByUserIdAndProfileIdOrderByCreatedAtDesc(String userId, String profileId);

    List<McpAccessToken> findByProfileIdOrderByCreatedAtDesc(String profileId);

    /** Token của CHÍNH user trong profile — sai user hay sai profile đều ra rỗng như nhau (không lộ token của người khác). */
    Optional<McpAccessToken> findByIdAndUserIdAndProfileId(String id, String userId, String profileId);

    Optional<McpAccessToken> findByIdAndProfileId(String id, String profileId);

    /** Thu hồi đúng một lần: token đã thu hồi giữ nguyên {@code revokedAt}/{@code revokedByUserId} cũ. Trả số dòng đổi. */
    @Modifying
    @Query("update McpAccessToken t set t.revokedAt = :now, t.revokedByUserId = :by where t.id = :id and t.revokedAt is null")
    int revoke(@Param("id") String id, @Param("by") String revokedByUserId, @Param("now") LocalDateTime now);

    /**
     * Khoá tư vấn theo (user, profile) giữ tới hết transaction: hai lượt tạo token song song khi đang có 4 token không
     * cùng lọt qua bước đếm. Cùng primitive {@code ProfileAccessRepository.acquireOwnersLock} (OC D2).
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireCreateLock(@Param("key") String key);
}
