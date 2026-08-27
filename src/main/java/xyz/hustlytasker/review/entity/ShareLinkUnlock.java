package xyz.hustlytasker.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Proof that a browser already unlocked a password-protected {@link ShareLink} — F08 A8. New table,
 * {@code V8__guest_share_extensions.sql}; no legacy equivalent (the Next.js app used a stateless JWT
 * cookie instead).
 *
 * <p>Same shape as {@link GuestSession}'s token, deliberately: opaque bearer token returned to the
 * client once, only {@code sha256(token)} stored here — keeps A3's "same mechanism as the guest token"
 * decision literally true, including revocability, rather than falling back to a stateless JWT for just
 * this one case.
 *
 * <p><b>KHÔNG kế thừa BaseEntity</b>: chỉ có {@code createdAt}, không có {@code updatedAt} — đúng khuôn
 * {@code UploadSession}/{@code GuestSession}/{@code GuestEmailVerification}.
 *
 * <p><b>KHÔNG implement WorkspaceScopedEntity</b>: không có cột {@code workspaceId}, xác minh gián tiếp
 * qua {@code ShareLink.workspaceId}.
 */
@Entity
@Table(name = "\"ShareLinkUnlock\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShareLinkUnlock {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"shareLinkId\"", nullable = false, columnDefinition = "text")
    private String shareLinkId;

    /** sha256(token thô) — đúng khuôn GuestSession.tokenHash. */
    @Column(name = "\"tokenHash\"", nullable = false, columnDefinition = "text")
    private String tokenHash;

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
