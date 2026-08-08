package xyz.hustlytasker.auth.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.auth.entity.PasswordResetOTP;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface PasswordResetOTPRepository extends JpaRepository<PasswordResetOTP, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PasswordResetOTP p WHERE p.email = :email AND p.consumedAt IS NULL AND p.invalidatedAt IS NULL AND p.expiresAt > :now ORDER BY p.createdAt DESC LIMIT 1")
    Optional<PasswordResetOTP> findLatestActiveOtpForUpdate(@Param("email") String email, @Param("now") LocalDateTime now);

    @Modifying
    @Query("UPDATE PasswordResetOTP p SET p.invalidatedAt = :now WHERE p.email = :email AND p.consumedAt IS NULL AND p.invalidatedAt IS NULL")
    void invalidateAllActiveForEmail(@Param("email") String email, @Param("now") LocalDateTime now);
}
