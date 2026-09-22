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

/**
 * V45 (VX-E04) — a note on a Document task's text, anchored by what it quotes (text-quote selector: quote, a little
 * context either side, offset as tie-breaker) and the version on screen. See the migration for the kinds and statuses.
 */
@Entity
@Table(name = "\"TaskDocumentComment\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskDocumentComment implements WorkspaceScopedEntity {

    public static final String COMMENT = "COMMENT";
    public static final String SUGGESTION = "SUGGESTION";
    public static final String OPEN = "OPEN";
    public static final String RESOLVED = "RESOLVED";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String REJECTED = "REJECTED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"taskId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"parentId\"", updatable = false, columnDefinition = "text")
    private String parentId;

    @Column(name = "kind", nullable = false, updatable = false, columnDefinition = "text")
    private String kind;

    @Column(name = "revision", nullable = false, updatable = false)
    private Integer revision;

    @Column(name = "quote", updatable = false, columnDefinition = "text")
    private String quote;

    @Column(name = "\"quotePrefix\"", updatable = false, columnDefinition = "text")
    private String quotePrefix;

    @Column(name = "\"quoteSuffix\"", updatable = false, columnDefinition = "text")
    private String quoteSuffix;

    @Column(name = "\"quoteStart\"", updatable = false)
    private Integer quoteStart;

    @Column(name = "suggestion", updatable = false, columnDefinition = "text")
    private String suggestion;

    @Column(name = "body", nullable = false, columnDefinition = "text")
    private String body;

    @Column(name = "status", nullable = false, columnDefinition = "text")
    private String status;

    @Column(name = "\"authorId\"", updatable = false, columnDefinition = "text")
    private String authorId;

    @Column(name = "\"resolvedById\"", columnDefinition = "text")
    private String resolvedById;

    @Column(name = "\"resolvedAt\"")
    private LocalDateTime resolvedAt;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;
}
