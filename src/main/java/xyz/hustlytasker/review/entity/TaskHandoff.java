package xyz.hustlytasker.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * V61 — what the next editor needs besides the project file: linked footage (a JSON array of {@code {label,url}}) and
 * handoff notes. One row per task, created the first time either is saved.
 */
@Entity
@Table(name = "\"TaskHandoff\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskHandoff implements ProfileScopedEntity {

    @Id
    @Column(name = "\"taskId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Column(name = "notes", nullable = false, columnDefinition = "text")
    private String notes = "";

    @Builder.Default
    @Column(name = "links", nullable = false, columnDefinition = "text")
    private String links = "[]";

    @Column(name = "\"updatedById\"", columnDefinition = "text")
    private String updatedById;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = LocalDateTime.now();
    }
}
