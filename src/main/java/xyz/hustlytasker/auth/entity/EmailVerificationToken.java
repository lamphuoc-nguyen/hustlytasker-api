package xyz.hustlytasker.auth.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"EmailVerificationToken\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EmailVerificationToken {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "email", nullable = false, columnDefinition = "text")
    private String email;

    @Column(name = "\"tokenHash\"", nullable = false, columnDefinition = "text")
    private String tokenHash;

    @Column(name = "purpose", nullable = false, columnDefinition = "text")
    @Builder.Default
    private String purpose = "EMAIL_VERIFICATION";

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"usedAt\"")
    private LocalDateTime usedAt;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    /** OC D6 (N11): {@code now} do caller lấy từ bean {@code Clock} — entity không tự đọc đồng hồ hệ thống. */
    public boolean isExpired(LocalDateTime now) {
        return expiresAt.isBefore(now);
    }

    public boolean isUsed() {
        return usedAt != null;
    }

    public boolean isValid(LocalDateTime now) {
        return !isExpired(now) && !isUsed();
    }
}
