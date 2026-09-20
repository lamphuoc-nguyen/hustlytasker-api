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
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/**
 * V30 — one external resource on a project's "Links" card. A project is a {@code Client} for now (a
 * campaign is a sub-client), so the row hangs off {@code clientId} and is deleted with it
 * ({@code ON DELETE CASCADE}). {@code profileId} is copied from the client so the table is on the profile
 * tenant axis ({@code WorkspaceScopedRepositoryTest}); every multi-row query filters it.
 */
@Entity
@Table(name = "\"ClientLink\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientLink implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"clientId\"", nullable = false, updatable = false)
    private Integer clientId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "url", nullable = false, columnDefinition = "text")
    private String url;

    @Column(name = "label", nullable = false, columnDefinition = "text")
    private String label;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "access", nullable = false)
    private ClientLinkAccess access = ClientLinkAccess.VIEW;

    @Column(name = "\"createdById\"", updatable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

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
