package xyz.hustlytasker.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/** V45 (VX-E04) — a Document task's text frozen as "Version n". Never edited after it is made. */
@Entity
@Table(name = "\"TaskDocumentRevision\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskDocumentRevision implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"taskId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "number", nullable = false, updatable = false)
    private Integer number;

    @Column(name = "html", updatable = false, columnDefinition = "text")
    private String html;

    @Column(name = "\"createdById\"", updatable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
