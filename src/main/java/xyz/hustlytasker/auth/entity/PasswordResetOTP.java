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

    @Column(name = "\"attemptCount\"", nullable = false)
    @Builder.Default
    private Integer attemptCount = 0;

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"consumedAt\"")
    private LocalDateTime consumedAt;

    @Column(name = "\"invalidatedAt\"")
    private LocalDateTime invalidatedAt;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    public boolean isExpired() {
        return expiresAt.isBefore(LocalDateTime.now());
    }

    public boolean isConsumed() {
        return consumedAt != null;
    }

    public boolean isInvalidated() {
        return invalidatedAt != null;
    }

    public boolean isValid() {
        return !isExpired() && !isConsumed() && !isInvalidated() && attemptCount < 5;
    }
}
