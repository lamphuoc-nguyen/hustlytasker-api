package xyz.hustlytasker.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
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
}
