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

import java.time.LocalDateTime;

/**
 * V55 — one task's value for one custom column. Every type is stored as text in a fixed shape the service writes and
 * validates (see {@code TaskColumnServiceImpl}); clearing a value deletes the row rather than storing an empty one.
 */
@Entity
@Table(name = "\"TaskColumnValue\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskColumnValue {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"columnId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String columnId;

    @Column(name = "\"taskId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "value", nullable = false, columnDefinition = "text")
    private String value;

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
