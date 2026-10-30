package xyz.hustlytasker.tenant.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.tenant.entity.ClientDownloadPolicy;

/** PATCH semantics: a null field keeps its current value. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateWorkspaceSettingsRequest {

    private Boolean extendedEditorPermissions;

    private Boolean supervisorReviewEveryRound;

    // VX-E06 — Media & workflow automations (T1, T2, T3).
    private Boolean advanceParentOnOutputsApproved;

    /** T2. Accepted while C2 is off; it is then stored but inactive (see the response's effective flag). */
    private Boolean reopenAfterClientFeedback;

    private Boolean autoSubmitRevisedVersions;

    /** VX-R02 — ALWAYS | AFTER_APPROVAL | MANUAL. */
    private ClientDownloadPolicy clientDownloadPolicy;

    // V66 — status automation v2: core switches C1-C3, editor lock T4, idle reminders T5.
    private Boolean moveToReviewWhenReady;

    private Boolean moveOnClientChanges;

    private Boolean markOverdueAndRemind;

    private Boolean lockStatusForEditors;

    /** V107 — Start gate: editors see a task's content only after Start (same permission as lockStatusForEditors). */
    private Boolean requireStartToView;

    private Boolean remindWhenIdle;

    private Boolean idleManagerReviewEnabled;

    /** Whole days, 1..30 — checked by the service (WORKSPACE_SETTINGS_IDLE_DAYS_INVALID) so MCP and API agree. */
    private Integer idleManagerReviewDays;

    private Boolean idleEditorFixEnabled;

    private Integer idleEditorFixDays;

    private Boolean idleClientEnabled;

    private Integer idleClientDays;

    /** V87 (payroll round E2) — the Monthly rank adds each editor's adjustments of the period before ranking. */
    private Boolean monthlyRankCountsAdjustments;
}
