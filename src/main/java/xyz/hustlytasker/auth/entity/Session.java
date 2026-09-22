package xyz.hustlytasker.auth.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"Session\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Session {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"refreshTokenHash\"", columnDefinition = "text")
    private String refreshTokenHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"clientType\"", nullable = false)
    @Builder.Default
    private ClientType clientType = ClientType.WEB;

    @Column(name = "\"deviceInfo\"", columnDefinition = "text")
    private String deviceInfo;

    @Column(name = "\"ipAddress\"", columnDefinition = "text")
    private String ipAddress;

    @Column(name = "\"userAgent\"", columnDefinition = "text")
    private String userAgent;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "\"expiresAt\"")
    private LocalDateTime expiresAt;

    @Column(name = "\"revokedAt\"")
    private LocalDateTime revokedAt;

    // The system admin this session was issued to while impersonating `userId`; null for ordinary
    // sessions. Refresh copies it onto the rotated session and back into the access token (V26).
    @Column(name = "\"impersonatorId\"", columnDefinition = "text")
    private String impersonatorId;

    /** OC D6 (N11): {@code now} do caller lấy từ bean {@code Clock} — entity không tự đọc đồng hồ hệ thống. */
    public boolean isExpired(LocalDateTime now) {
        return expiresAt != null && expiresAt.isBefore(now);
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public boolean isValid(LocalDateTime now) {
        return !isRevoked() && !isExpired(now);
    }
}
