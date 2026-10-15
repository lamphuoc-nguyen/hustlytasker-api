package xyz.hustlytasker.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/**
 * W5-C (V73) — one person at a client, in the agency's contact directory. {@code clientId} is the BRAND (a root
 * {@code Client}); {@code projectId} one of its projects (a sub-client), {@code null} = the whole brand. {@code profileId}
 * is copied from the brand, so the row sits on the profile tenant axis like {@code Client}/{@code ClientLink}.
 *
 * <p>PII: read and written by workspace OWNER/ADMIN only ({@code ClientContactServiceImpl}). The Slack webhook is stored
 * encrypted ({@code TokenEncryptionService}) and never returned — responses carry "configured" + its last 4 characters.
 */
// W5 review fix: an entity save (the agency editing the contact) writes only the columns it changed, so it can never
// write back a stale "not opted out" over a concurrent public unsubscribe (which is a conditional UPDATE, V74).
@DynamicUpdate
@Entity
@Table(name = "\"ClientContact\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientContact implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    /** The brand (root client). A contact never moves to another brand. */
    @Column(name = "\"clientId\"", nullable = false, updatable = false)
    private Integer clientId;

    /** A project (sub-client) of the brand; {@code null} = every task of the brand. */
    @Column(name = "\"projectId\"")
    private Integer projectId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    /** Lower-cased. */
    @Column(name = "email", columnDefinition = "text")
    private String email;

    /** E.164, e.g. {@code +84901234567}. */
    @Column(name = "\"phoneE164\"", columnDefinition = "text")
    private String phoneE164;

    /** AES-GCM ciphertext of the https://hooks.slack.com/services/... URL. */
    @Column(name = "\"slackWebhookEncrypted\"", columnDefinition = "text")
    private String slackWebhookEncrypted;

    @Column(name = "\"slackWebhookLast4\"", columnDefinition = "text")
    private String slackWebhookLast4;

    @Builder.Default
    @Column(name = "\"emailEnabled\"", nullable = false)
    private boolean emailEnabled = false;

    @Builder.Default
    @Column(name = "\"whatsappEnabled\"", nullable = false)
    private boolean whatsappEnabled = false;

    @Builder.Default
    @Column(name = "\"slackEnabled\"", nullable = false)
    private boolean slackEnabled = false;

    @Column(name = "note", columnDefinition = "text")
    private String note;

    /** Token of the unsubscribe link every client email carries (per contact + channel: only email has a link). */
    @Column(name = "\"emailUnsubscribeToken\"", nullable = false, columnDefinition = "text")
    private String emailUnsubscribeToken;

    /**
     * The person opted out of email. The agency's toggle is left as it was. A copy of V74's {@code "ClientEmailOptOut"}
     * (the opt-out belongs to the ADDRESS within the profile), kept in step by the contact service.
     */
    @Column(name = "\"emailUnsubscribedAt\"")
    private LocalDateTime emailUnsubscribedAt;

    @Column(name = "\"createdById\"", updatable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "\"archivedAt\"")
    private LocalDateTime archivedAt;

    /**
     * Video review R3 (V91, owner answer Q1 = C) — the workspace whose contact list this row belongs to. {@code null} = an
     * ORIGINAL SHARED row from before the conversion: never listed or edited any more, kept as the conversion's source and
     * because personal-link invites made before the conversion still point at it (they keep their exact audience).
     */
    @Column(name = "\"workspaceId\"", updatable = false, columnDefinition = "text")
    private String workspaceId;

    /** The shared row this workspace copy was converted from (V91 / restore); provenance only. */
    @Column(name = "\"legacyContactId\"", updatable = false, columnDefinition = "text")
    private String legacyContactId;

    @Column(name = "\"convertedAt\"", updatable = false)
    private LocalDateTime convertedAt;

    @Column(name = "\"projectFolderId\"", updatable = false, columnDefinition = "text")
    private String projectFolderId;

    @Column(name = "\"copiedFromContactId\"", updatable = false, columnDefinition = "text")
    private String copiedFromContactId;

    @Column(name = "\"copyOperationId\"", updatable = false, columnDefinition = "text")
    private String copyOperationId;

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public boolean isArchived() {
        return archivedAt != null;
    }

    /** A pre-conversion shared row (see {@link #workspaceId}). */
    public boolean isShared() {
        return workspaceId == null;
    }
}
