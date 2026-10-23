package xyz.hustlytasker.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * V101 (UX core-flow B2) — one "Request changes" note a client wrote in the client portal, kept per time it was saved, with
 * the version the portal showed them and the date. Before V101 the only copy was {@code Task.clientFeedback}, overwritten by
 * the next note and unreadable once a new version came. Insert-only (no {@code updatedAt}, like {@link ReviewActivity}).
 *
 * <p>Owned and written by this module (review/package-info.java): the portal saves a note through the port
 * {@code review.portal.ClientNoteRecorder}, in the decision's transaction. Read by staff only
 * ({@code GET /api/v1/tasks/{taskId}/client-notes}, the task read guard); never sent to the portal or to {@code /r/} guests.
 *
 * <p>{@code assetId}/{@code versionId}/{@code versionNumber} are plain values (no FK): the note outlives a trashed or purged
 * version. All three null when the portal showed no deliverable (a link-only task) and on rows V101 back-filled.
 */
@Entity
@Table(name = "\"TaskClientNote\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskClientNote implements WorkspaceScopedEntity {

    /** The only source today; the table's CHECK lists every allowed value. */
    public static final String SOURCE_PORTAL = "PORTAL";

    /** Assigned by the writer (a UUID); V101's back-fill uses {@code 'backfill-' || taskId}. */
    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"taskId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "source", nullable = false, updatable = false, columnDefinition = "text")
    private String source;

    @Column(name = "body", nullable = false, updatable = false, columnDefinition = "text")
    private String body;

    /** The portal link's client name when the note was written (a snapshot); null when unknown. */
    @Column(name = "\"authorLabel\"", updatable = false, columnDefinition = "text")
    private String authorLabel;

    @Column(name = "\"assetId\"", updatable = false, columnDefinition = "text")
    private String assetId;

    @Column(name = "\"versionId\"", updatable = false, columnDefinition = "text")
    private String versionId;

    @Column(name = "\"versionNumber\"", updatable = false)
    private Integer versionNumber;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
