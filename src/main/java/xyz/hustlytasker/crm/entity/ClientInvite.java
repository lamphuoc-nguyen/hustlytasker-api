package xyz.hustlytasker.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * W5-C (V73) — one contact invited to one task: the PERSONAL link {@code /r/i/{token}}. The token itself is never
 * stored in plain text: {@code tokenHash} (sha256) is the lookup, {@code tokenEncrypted} (AES-GCM) rebuilds the link
 * for later messages. At most one live (non-revoked) invite per (contact, task) — a partial unique index.
 */
// W5 review fix: an entity save writes only the columns it changed — never a revokedAt read before a concurrent revoke.
// The writes that race (open, revoke) are conditional UPDATEs in ClientInviteRepository anyway.
@DynamicUpdate
@Entity
@Table(name = "\"ClientInvite\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientInvite implements WorkspaceScopedEntity {

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"contactId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String contactId;

    @Column(name = "\"taskId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"tokenHash\"", nullable = false, updatable = false, columnDefinition = "text")
    private String tokenHash;

    @Column(name = "\"tokenEncrypted\"", nullable = false, columnDefinition = "text")
    private String tokenEncrypted;

    @Column(name = "\"createdById\"", updatable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"revokedAt\"")
    private LocalDateTime revokedAt;

    @Column(name = "\"revokedById\"", columnDefinition = "text")
    private String revokedById;

    @Column(name = "\"lastOpenedAt\"")
    private LocalDateTime lastOpenedAt;

    public boolean isRevoked() {
        return revokedAt != null;
    }
}
