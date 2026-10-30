package xyz.hustlytasker.tenant.dto.response;

import xyz.hustlytasker.tenant.entity.ClientDownloadPolicy;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;

import java.time.LocalDateTime;

/**
 * A workspace's review policies and automation switches; {@code updatedAt} is null while the workspace still runs on
 * the defaults. {@code reopenAfterClientFeedback} is the stored T2 value; {@code reopenAfterClientFeedbackEffective}
 * says whether T2 actually acts (it needs C2, {@code moveOnClientChanges}) — the screen greys T2 out when they differ.
 * {@code monthlyRankCountsAdjustments} (V87, payroll round E2): the Monthly rank adds each editor's adjustments of the
 * period before ranking (off by default). {@code requireStartToView} (V107, Start gate): a task's assigned editor sees its
 * content only after pressing Start (off by default).
 */
public record WorkspaceSettingsResponse(
        String workspaceId,
        boolean extendedEditorPermissions,
        boolean supervisorReviewEveryRound,
        boolean advanceParentOnOutputsApproved,
        boolean reopenAfterClientFeedback,
        boolean reopenAfterClientFeedbackEffective,
        LocalDateTime reopenAfterClientFeedbackSince,
        boolean autoSubmitRevisedVersions,
        ClientDownloadPolicy clientDownloadPolicy,
        boolean moveToReviewWhenReady,
        boolean moveOnClientChanges,
        boolean markOverdueAndRemind,
        boolean lockStatusForEditors,
        boolean requireStartToView,
        boolean remindWhenIdle,
        boolean idleManagerReviewEnabled,
        int idleManagerReviewDays,
        boolean idleEditorFixEnabled,
        int idleEditorFixDays,
        boolean idleClientEnabled,
        int idleClientDays,
        boolean monthlyRankCountsAdjustments,
        String updatedById,
        LocalDateTime updatedAt
) {
    public static WorkspaceSettingsResponse from(WorkspaceSettings s) {
        return new WorkspaceSettingsResponse(s.getWorkspaceId(), s.isExtendedEditorPermissions(),
                s.isSupervisorReviewEveryRound(), s.isAdvanceParentOnOutputsApproved(), s.isReopenAfterClientFeedback(),
                s.isReopenAfterClientFeedback() && s.isMoveOnClientChanges(), s.getReopenAfterClientFeedbackSince(),
                s.isAutoSubmitRevisedVersions(), s.getClientDownloadPolicy(),
                s.isMoveToReviewWhenReady(), s.isMoveOnClientChanges(), s.isMarkOverdueAndRemind(),
                s.isLockStatusForEditors(), s.isRequireStartToView(), s.isRemindWhenIdle(),
                s.isIdleManagerReviewEnabled(), s.getIdleManagerReviewDays(),
                s.isIdleEditorFixEnabled(), s.getIdleEditorFixDays(),
                s.isIdleClientEnabled(), s.getIdleClientDays(),
                s.isMonthlyRankCountsAdjustments(),
                s.getUpdatedById(), s.getUpdatedAt());
    }
}
