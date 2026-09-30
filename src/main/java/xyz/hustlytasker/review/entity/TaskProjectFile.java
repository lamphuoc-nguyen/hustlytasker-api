package xyz.hustlytasker.review.entity;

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
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/**
 * V61 — a task's editing project backed up to R2 (the task view's "Project file" tab). Every upload is kept; the newest
 * READY one is the current file. Only READY rows are listed, downloaded and counted towards storage.
 */
@Entity
@Table(name = "\"TaskProjectFile\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskProjectFile implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"taskId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"fileName\"", nullable = false, columnDefinition = "text")
    private String fileName;

    @Column(name = "\"contentType\"", columnDefinition = "text")
    private String contentType;

    @Builder.Default
    @Column(name = "\"sizeBytes\"", nullable = false)
    private Long sizeBytes = 0L;

    @Column(name = "\"r2Key\"", nullable = false, updatable = false, columnDefinition = "text")
    private String r2Key;

    /** PENDING until the upload is confirmed, then READY. */
    @Builder.Default
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private String status = "PENDING";

    @Column(name = "\"uploadedById\"", columnDefinition = "text")
    private String uploadedById;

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
