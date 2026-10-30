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
 * V33 — a workspace's review policies (Velox agency settings, "Team permissions") and, since V46/V66, its "Media &amp;
 * workflow" automation switches. Keyed by the workspace itself; no row means the defaults ({@link #defaults}). Every
 * automation switch (C1-C3, T1-T5) defaults OFF — owner decision 2026-10-04, V70: an agency turns on what it wants.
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
    // Off by default like T1-T5 (V70, owner decision 2026-10-04 — spec 17/18 item 5 had C1-C3 on).

    /** C1 — a finished cut moves the task into review (V1, E1, E1b). Off: no move, but the "ready" notice and V7 still run. */
    @Builder.Default
    @Column(name = "\"moveToReviewWhenReady\"", nullable = false)
    private boolean moveToReviewWhenReady = false;

    /** C2 — the client's "Request changes" moves the task (V5). T2 is inactive while this is off. */
    @Builder.Default
    @Column(name = "\"moveOnClientChanges\"", nullable = false)
    private boolean moveOnClientChanges = false;

    /** C3 — tasks past their deadline turn overdue, and the 24h/1h deadline reminders go out (D1, D2). */
    @Builder.Default
    @Column(name = "\"markOverdueAndRemind\"", nullable = false)
    private boolean markOverdueAndRemind = false;

    /** T4 — editors can't drag or use the status menu; Start / Submit / Confirm fix done and automations still work. */
    @Builder.Default
    @Column(name = "\"lockStatusForEditors\"", nullable = false)
    private boolean lockStatusForEditors = false;

    /**
     * V107 (Start gate, owner decisions 2026-10-28) — "Require Start before editors see a task": a task's assigned editor
     * gets it without its content until they press Start (task.util.StartGate). Separate from T4; off by default.
     */
    @Builder.Default
    @Column(name = "\"requireStartToView\"", nullable = false)
    private boolean requireStartToView = false;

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
     * V87 (payroll round E2, owner answer of 2026-10-14) — the Monthly rank (Reports &amp; Analytics) adds each editor's
     * adjustments of the period before ranking; off: task pay only, the order the Lock's bonus tiers use. Off by default.
     * Only how the ranking is shown: bonuses given at Lock never change. The payroll module reads it through
     * {@code WorkspaceSettingsService.monthlyRankCountsAdjustments}.
     */
    @Builder.Default
    @Column(name = "\"monthlyRankCountsAdjustments\"", nullable = false)
    private boolean monthlyRankCountsAdjustments = false;

    /**
     * When T2 ({@link #reopenAfterClientFeedback}) last started counting: only client comments written after this
     * reopen a task, so turning T2 on never acts on old feedback. Null whenever T2 is off.
     */
    @Column(name = "\"reopenAfterClientFeedbackSince\"")
    private LocalDateTime reopenAfterClientFeedbackSince;

    /**
     * V75 (owner decision 2026-10-08) — when T5 ({@link #remindWhenIdle}) was last switched on: the reminder job counts each
     * wait from the later of the status entry and this, so switching T5 on never reminds about waits that started before.
     * Null whenever T5 is off. The frame of {@code Task.statusChangedAt}: the JVM's local time.
     */
    @Column(name = "\"remindWhenIdleSince\"")
    private LocalDateTime remindWhenIdleSince;

    /**
     * V75 (spec 7.1, no retroactive effect) — when C3 ({@link #markOverdueAndRemind}) was last switched on, in the deadlines'
     * frame (UTC since V108; Vietnam wall time before): a deadline that fell due before it passed while C3 was off, and is never flipped nor
     * announced. Stamped by the settings service; null while C3 is off. Null with C3 on (a row written outside the service)
     * reads as "on since always" — see {@code TaskDeadlineSweepRepository}.
     */
    @Column(name = "\"markOverdueAndRemindSince\"")
    private LocalDateTime markOverdueAndRemindSince;

    @Column(name = "\"updatedById\"", columnDefinition = "text")
    private String updatedById;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    public static WorkspaceSettings defaults(String workspaceId) {
        return WorkspaceSettings.builder().workspaceId(workspaceId).build();
    }

    // (copyFor — the settings copy of the monthly rollover — went with Roll over: payroll period round A, KE-HOACH-KY-LUONG §2.7.)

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
        // Same for T5 (V75): on => a start the reminder job counts from; off => none. updatedAt is the JVM's local time,
        // the frame of Task.statusChangedAt.
        if (!remindWhenIdle) {
            remindWhenIdleSince = null;
        } else if (remindWhenIdleSince == null) {
            remindWhenIdleSince = updatedAt;
        }
        // C3 (V75): off => no start. On without one is left as is (read as "on since always"): the service stamps it in
        // the deadlines' frame, which this hook has no clock for.
        if (!markOverdueAndRemind) {
            markOverdueAndRemindSince = null;
        }
    }
}
