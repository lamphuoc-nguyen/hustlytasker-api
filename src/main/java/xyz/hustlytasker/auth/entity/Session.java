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

    // QA VQ-08/VQ-09 (V77) — the three columns below describe the SIGN-IN this row belongs to, and every rotation copies them
    // unchanged onto the row it creates. All three are NULL on rows written before V77 (see rootAuthenticatedAt()).

    /** One id per real sign-in; the access token's {@code sid} claim. The JWT filter accepts a token only while its family has a live row. */
    @Column(name = "\"familyId\"", columnDefinition = "text")
    private String familyId;

    /** When the person really signed in (for an impersonation: the admin's own sign-in). */
    @Column(name = "\"authenticatedAt\"")
    private LocalDateTime authenticatedAt;

    /** The hard end of the sign-in: {@code expiresAt} is clipped to it and refresh is refused once it is reached. */
    @Column(name = "\"absoluteExpiresAt\"")
    private LocalDateTime absoluteExpiresAt;

    /** The sign-in time, falling back to {@code createdAt} for a row written before V77 (owner decision 2026-10-09). */
    public LocalDateTime rootAuthenticatedAt() {
        return authenticatedAt != null ? authenticatedAt : createdAt;
    }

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
