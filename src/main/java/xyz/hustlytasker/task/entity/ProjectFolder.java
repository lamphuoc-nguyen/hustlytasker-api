package xyz.hustlytasker.task.entity;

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
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * A workspace project's task grouping and independent content scope. V93 adds staged legacy setup, own CRM content
 * and an ID-bound Storage root. Soft deletion preserves those resources and unfiles tasks in one transaction.
 */
@Entity
@Table(name = "\"ProjectFolder\"", schema = "public")
@org.hibernate.annotations.SQLRestriction("\"deletedAt\" IS NULL")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectFolder implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"clientId\"", nullable = false, updatable = false)
    private Integer clientId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Builder.Default
    @Column(name = "\"sortOrder\"", nullable = false)
    private Integer sortOrder = 0;

    @Column(name = "\"createdById\"", columnDefinition = "text")
    private String createdById;

    @Builder.Default
    @Column(name = "\"resourceMode\"", nullable = false, columnDefinition = "text")
    private String resourceMode = "INDEPENDENT";

    @Column(name = "\"activatedAt\"")
    private LocalDateTime activatedAt;

    @Column(name = "\"activatedById\"", columnDefinition = "text")
    private String activatedById;

    @Column(name = "\"deletedAt\"")
    private LocalDateTime deletedAt;

    @Column(name = "\"deletedById\"", columnDefinition = "text")
    private String deletedById;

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
