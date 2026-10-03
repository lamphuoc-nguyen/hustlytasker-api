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

    // ---- V66 — status automation v2 (spec 7.3-7.5). Other modules read these through AutomationSwitches. ----

    /** C1 — a finished cut moves the task into review (V1, E1, E1b). Off: no move, but the "ready" notice and V7 still run. */
    @Builder.Default
    @Column(name = "\"moveToReviewWhenReady\"", nullable = false)
    private boolean moveToReviewWhenReady = true;

    /** C2 — the client's "Request changes" moves the task (V5). T2 is inactive while this is off. */
    @Builder.Default
    @Column(name = "\"moveOnClientChanges\"", nullable = false)
    private boolean moveOnClientChanges = true;

    /** C3 — tasks past their deadline turn overdue, and the 24h/1h deadline reminders go out (D1, D2). */
    @Builder.Default
    @Column(name = "\"markOverdueAndRemind\"", nullable = false)
    private boolean markOverdueAndRemind = true;

    /** T4 — editors can't drag or use the status menu; Start / Submit / Confirm fix done and automations still work. */
    @Builder.Default
    @Column(name = "\"lockStatusForEditors\"", nullable = false)
    private boolean lockStatusForEditors = false;

    /** T5 — master switch for the idle reminders below; a sub-item only reminds while this is on too. */
    @Builder.Default
    @Column(name = "\"remindWhenIdle\"", nullable = false)
    private boolean remindWhenIdle = false;

    /** T5 · waiting for manager review (A2, A4, A7). */
    @Builder.Default
    @Column(name = "\"idleManagerReviewEnabled\"", nullable = false)
    private boolean idleManagerReviewEnabled = true;

    @Builder.Default
    @Column(name = "\"idleManagerReviewDays\"", nullable = false)
    private int idleManagerReviewDays = 1;

    /** T5 · waiting for the editor's fix (A3, A6). */
    @Builder.Default
    @Column(name = "\"idleEditorFixEnabled\"", nullable = false)
    private boolean idleEditorFixEnabled = true;

    @Builder.Default
    @Column(name = "\"idleEditorFixDays\"", nullable = false)
    private int idleEditorFixDays = 1;

    /** T5 · waiting for the client (A5) — the manager is reminded, to chase the client. */
    @Builder.Default
    @Column(name = "\"idleClientEnabled\"", nullable = false)
    private boolean idleClientEnabled = true;

    @Builder.Default
    @Column(name = "\"idleClientDays\"", nullable = false)
    private int idleClientDays = 3;

    /**
     * When T2 ({@link #reopenAfterClientFeedback}) last started counting: only client comments written after this
     * reopen a task, so turning T2 on never acts on old feedback. Null whenever T2 is off.
     */
    @Column(name = "\"reopenAfterClientFeedbackSince\"")
    private LocalDateTime reopenAfterClientFeedbackSince;

    @Column(name = "\"updatedById\"", columnDefinition = "text")
    private String updatedById;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    public static WorkspaceSettings defaults(String workspaceId) {
        return WorkspaceSettings.builder().workspaceId(workspaceId).build();
    }

    /**
     * Spec 7.1 rollover: the next month's workspace starts with every setting of this one. T2 restarts counting at
     * {@code now}, so the new workspace never acts on feedback from before it existed.
     */
    public WorkspaceSettings copyFor(String newWorkspaceId, String actorUserId, LocalDateTime now) {
        return WorkspaceSettings.builder()
                .workspaceId(newWorkspaceId)
                .extendedEditorPermissions(extendedEditorPermissions)
                .supervisorReviewEveryRound(supervisorReviewEveryRound)
                .advanceParentOnOutputsApproved(advanceParentOnOutputsApproved)
                .reopenAfterClientFeedback(reopenAfterClientFeedback)
                .autoSubmitRevisedVersions(autoSubmitRevisedVersions)
                .clientDownloadPolicy(clientDownloadPolicy)
                .moveToReviewWhenReady(moveToReviewWhenReady)
                .moveOnClientChanges(moveOnClientChanges)
                .markOverdueAndRemind(markOverdueAndRemind)
                .lockStatusForEditors(lockStatusForEditors)
                .remindWhenIdle(remindWhenIdle)
                .idleManagerReviewEnabled(idleManagerReviewEnabled)
                .idleManagerReviewDays(idleManagerReviewDays)
                .idleEditorFixEnabled(idleEditorFixEnabled)
                .idleEditorFixDays(idleEditorFixDays)
                .idleClientEnabled(idleClientEnabled)
                .idleClientDays(idleClientDays)
                .reopenAfterClientFeedbackSince(reopenAfterClientFeedback ? now : null)
                .updatedById(actorUserId)
                .build();
    }

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = LocalDateTime.now();
        // Keep "T2 on ⇔ a start time" true for every write, including rows saved outside WorkspaceSettingsServiceImpl.
        if (!reopenAfterClientFeedback) {
            reopenAfterClientFeedbackSince = null;
        } else if (reopenAfterClientFeedbackSince == null) {
            reopenAfterClientFeedbackSince = updatedAt;
        }
    }
}
