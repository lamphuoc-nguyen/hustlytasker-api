package xyz.hustlytasker.auth.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"PasswordResetOTP\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PasswordResetOTP {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "email", nullable = false, columnDefinition = "text")
    private String email;

    @Column(name = "\"otpHash\"", nullable = false, columnDefinition = "text")
    private String otpHash;

    // PASSWORD_RESET hoặc EMAIL_MIGRATION (dùng chung cơ chế OTP cho luồng migrate email
    // tài khoản cũ) — hiện AuthServiceImpl chỉ phát sinh PASSWORD_RESET.
    @Column(name = "purpose", nullable = false, columnDefinition = "text")
    @Builder.Default
    private String purpose = "PASSWORD_RESET";

    @Column(name = "\"attemptCount\"", nullable = false)
    @Builder.Default
    private Integer attemptCount = 0;

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"consumedAt\"")
    private LocalDateTime consumedAt;

    @Column(name = "\"invalidatedAt\"")
    private LocalDateTime invalidatedAt;

    @Column(name = "\"ipAddress\"", columnDefinition = "text")
    private String ipAddress;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    /** OC D6 (N11): {@code now} do caller lấy từ bean {@code Clock} — entity không tự đọc đồng hồ hệ thống. */
    public boolean isExpired(LocalDateTime now) {
        return expiresAt.isBefore(now);
    }

    public boolean isConsumed() {
        return consumedAt != null;
    }

    public boolean isInvalidated() {
        return invalidatedAt != null;
    }

    public boolean isValid(LocalDateTime now) {
        return !isExpired(now) && !isConsumed() && !isInvalidated() && attemptCount < 5;
    }
}
