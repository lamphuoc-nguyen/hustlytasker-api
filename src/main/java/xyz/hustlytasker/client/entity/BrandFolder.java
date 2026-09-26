package xyz.hustlytasker.client.entity;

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

import java.time.LocalDateTime;

/**
 * V57 — a heading brands are grouped under in the sidebar ("Retainer clients", "One-off projects", or whatever this
 * agency files its brands by). Replaces {@code Client.clientGroup}, which could only ever be one of two values.
 *
 * <p>A folder exists on its own: it is made empty and brands are moved into it, it can be renamed without touching
 * them, and deleting it deletes only the heading — the brands go back to the tree's top level.
 *
 * <p>Profile-scoped, like {@link Client} itself.
 */
@Entity
@Table(name = "\"BrandFolder\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BrandFolder {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    /** Ascending. The tree shows folders in this order, then the brands with no folder. */
    @Builder.Default
    @Column(name = "position", nullable = false)
    private Integer position = 0;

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
