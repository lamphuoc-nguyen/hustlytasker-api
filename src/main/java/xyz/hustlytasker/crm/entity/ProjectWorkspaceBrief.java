package xyz.hustlytasker.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Video review R3 (V90, owner answer Q1 = C) — one workspace's Brief of one project. Each workspace of the agency keeps its
 * own copy; no row = no brief (revision 0). {@code revision} is the compare-and-set target of autosave: every write is
 * {@code WHERE revision = baseRevision} and bumps it, so a stale save gets 1616 and never overwrites newer content.
 *
 * <p>Written only through the native CAS statements of {@code ProjectWorkspaceBriefRepository} (never an entity save), so
 * two concurrent writers cannot both win. {@code legacyClientId}/{@code convertedAt} mark rows the V91 conversion copied from
 * the old shared {@code Client.brief}; provenance only, never read as content.
 */
@Entity
@Table(name = "\"ProjectWorkspaceBrief\"", schema = "public")
@IdClass(ProjectWorkspaceBrief.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectWorkspaceBrief implements WorkspaceScopedEntity {

    @Id
    @Column(name = "\"clientId\"", nullable = false, updatable = false)
    private Integer clientId;

    @Id
    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "content", columnDefinition = "text")
    private String content;

    @Column(name = "revision", nullable = false)
    private long revision;

    @Column(name = "\"updatedAt\"")
    private LocalDateTime updatedAt;

    @Column(name = "\"updatedById\"", columnDefinition = "text")
    private String updatedById;

    @Column(name = "\"legacyClientId\"")
    private Integer legacyClientId;

    @Column(name = "\"convertedAt\"")
    private LocalDateTime convertedAt;

    @Column(name = "\"createdAt\"", nullable = false, insertable = false, updatable = false)
    private LocalDateTime createdAt;

    /** Composite key ({@code clientId}, {@code workspaceId}). */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private Integer clientId;
        private String workspaceId;
    }
}
