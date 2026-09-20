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
 * V32 — a subfolder inside a Velox project that groups its tasks ("Production", "Client revisions"). Not a Storage
 * folder: it holds no files. Per workspace (like the tasks) and per project ({@code clientId}); tasks point at it through
 * {@code Task.projectFolderId}, which the DB nulls when the folder is deleted.
 */
@Entity
@Table(name = "\"ProjectFolder\"", schema = "public")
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
