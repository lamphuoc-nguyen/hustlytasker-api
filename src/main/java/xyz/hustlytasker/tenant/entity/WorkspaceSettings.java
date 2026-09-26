package xyz.hustlytasker.tenant.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * V33 — a workspace's review policies (Velox agency settings, "Team permissions"). Keyed by the workspace itself; no row
 * means the defaults ({@link #defaults}), which are the behaviour before this table existed.
 */
@Entity
@Table(name = "\"WorkspaceSettings\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WorkspaceSettings implements WorkspaceScopedEntity {

    @Id
    @Column(name = "\"workspaceId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String workspaceId;

    /** The task's assigned editor may Approve & send their own cut to the client (normally admin-only). */
    @Builder.Default
    @Column(name = "\"extendedEditorPermissions\"", nullable = false)
    private boolean extendedEditorPermissions = false;

    /** Once a cut has been with the client, later rounds need an admin to send — even with extended permissions. */
    @Builder.Default
    @Column(name = "\"supervisorReviewEveryRound\"", nullable = false)
    private boolean supervisorReviewEveryRound = true;

    /** V46 (VX-E06) — a parent goes to the client once every output is approved; output decisions then reset. */
    @Builder.Default
    @Column(name = "\"advanceParentOnOutputsApproved\"", nullable = false)
    private boolean advanceParentOnOutputsApproved = false;

    /** V46 — client comments reopen the task for changes after a quiet spell (review module's REOPEN_DELAY). */
    @Builder.Default
    @Column(name = "\"reopenAfterClientFeedback\"", nullable = false)
    private boolean reopenAfterClientFeedback = false;

    /** V46 — a revised cut goes back for review by itself once processed (the "Confirm fix done" step). */
    @Builder.Default
    @Column(name = "\"autoSubmitRevisedVersions\"", nullable = false)
    private boolean autoSubmitRevisedVersions = false;

    /** V52 (VX-R02) — when a client may download a deliverable. */
    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "\"clientDownloadPolicy\"", nullable = false, columnDefinition = "text")
    private ClientDownloadPolicy clientDownloadPolicy = ClientDownloadPolicy.AFTER_APPROVAL;

    @Column(name = "\"updatedById\"", columnDefinition = "text")
    private String updatedById;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    public static WorkspaceSettings defaults(String workspaceId) {
        return WorkspaceSettings.builder().workspaceId(workspaceId).build();
    }

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = LocalDateTime.now();
    }
}
