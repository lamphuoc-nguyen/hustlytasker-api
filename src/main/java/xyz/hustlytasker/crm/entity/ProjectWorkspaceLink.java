package xyz.hustlytasker.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * Video review R3 (V91, owner answer Q1 = C) — one entry of a project's "Links" card, owned by ONE workspace. Replaces the
 * shared {@link ClientLink} rows as the card's content; those stay untouched as the conversion's source.
 * {@code legacyLinkId}/{@code convertedAt}: set on rows the V91 conversion (or a restore) copied from a {@link ClientLink};
 * provenance only, never read as content.
 */
@Entity
@Table(name = "\"ProjectWorkspaceLink\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectWorkspaceLink implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"clientId\"", nullable = false, updatable = false)
    private Integer clientId;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "url", nullable = false, columnDefinition = "text")
    private String url;

    @Column(name = "label", nullable = false, columnDefinition = "text")
    private String label;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "access", nullable = false, columnDefinition = "text")
    private ClientLinkAccess access = ClientLinkAccess.VIEW;

    @Column(name = "\"createdById\"", updatable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "\"legacyLinkId\"", updatable = false, columnDefinition = "text")
    private String legacyLinkId;

    @Column(name = "\"convertedAt\"", updatable = false)
    private LocalDateTime convertedAt;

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
}
