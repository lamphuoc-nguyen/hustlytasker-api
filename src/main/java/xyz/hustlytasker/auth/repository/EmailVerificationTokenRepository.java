package xyz.hustlytasker.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.entity.EmailVerificationToken;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface EmailVerificationTokenRepository extends JpaRepository<EmailVerificationToken, String> {

    // Lọc purpose ngay trong query, không load-rồi-so-sánh (F01-6) — bảng này chứa cả token
    // EMAIL_VERIFICATION lẫn PASSWORD_RESET, nên thiếu điều kiện này thì 1 loại token dùng
    // được ở endpoint dành cho loại kia. Cùng nguyên tắc probe-pattern đã áp dụng ở F03.
    Optional<EmailVerificationToken> findByTokenHashAndPurposeAndUsedAtIsNull(String tokenHash, String purpose);

    @Modifying
    @Query("UPDATE EmailVerificationToken t SET t.usedAt = :now WHERE t.userId = :userId AND t.purpose = :purpose AND t.usedAt IS NULL")
    void invalidatePreviousTokens(@Param("userId") String userId, @Param("purpose") String purpose, @Param("now") LocalDateTime now);

    /**
     * F16 D5 (cron auth-cleanup, edge #15) — xoá token đã HẾT HẠN.
     *
     * <p>Chỉ một vị ngữ, đúng như diagram vẽ. Hai cột {@code usedAt}/{@code purpose} mà diagram không
     * vẽ KHÔNG cần vế riêng: một token đã dùng vẫn mang {@code expiresAt} của nó và sẽ rơi vào lưới
     * này ngay khi hạn qua (cửa sổ sống của token tính bằng giờ, không phải ngày), nên thêm
     * {@code or usedAt is not null} chỉ dọn sớm hơn vài giờ mà lại là một vị ngữ diagram không có.
     *
     * <p>Xoá ở đây KHÔNG mất mát: một token hết hạn đã bị
     * {@link #findByTokenHashAndPurposeAndUsedAtIsNull} + kiểm hạn từ chối từ trước khi cron chạy.
     * Cùng lý lẽ với {@code GuestShareJanitor.purgeExpiredShareLinkUnlocks} của F08.
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM EmailVerificationToken t WHERE t.expiresAt < :now")
    int deleteExpired(@Param("now") LocalDateTime now);
}
