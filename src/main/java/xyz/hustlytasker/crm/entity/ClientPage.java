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
 * V59 — one extra card on a project page ("+ New page"): a DOCUMENT (rich text) or LINKS (a titled list of URLs,
 * kept as a JSON array in {@code content}). Hangs off {@code clientId} like {@link ClientLink} and is deleted with
 * the client ({@code ON DELETE CASCADE}); {@code profileId} is copied from the client for the tenant axis.
 */
@Entity
@Table(name = "\"ClientPage\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientPage implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"clientId\"", nullable = false, updatable = false)
    private Integer clientId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false)
    private ClientPageKind kind;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "section", nullable = false)
    private ClientPageSection section = ClientPageSection.MANAGEMENT;

    @Column(name = "title", nullable = false, columnDefinition = "text")
    private String title;

    @Builder.Default
    @Column(name = "content", nullable = false, columnDefinition = "text")
    private String content = "";

    @Column(name = "\"createdById\"", updatable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"updatedById\"", columnDefinition = "text")
    private String updatedById;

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
