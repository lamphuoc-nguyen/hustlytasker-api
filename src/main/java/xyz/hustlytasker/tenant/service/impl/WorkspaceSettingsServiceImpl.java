package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.tenant.dto.request.UpdateWorkspaceSettingsRequest;
import xyz.hustlytasker.tenant.dto.response.WorkspaceSettingsResponse;
import xyz.hustlytasker.tenant.entity.ClientDownloadPolicy;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;

@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceSettingsServiceImpl implements WorkspaceSettingsService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceSettingsRepository settingsRepository;
    private final ProfileQuotaPort profileQuotaPort;
    private final AuditPort tenantAuditPort;

    @Override
    @Transactional(readOnly = true)
    public WorkspaceSettingsResponse get(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        return WorkspaceSettingsResponse.from(load(workspaceId));
    }

    @Override
    @Transactional
    public WorkspaceSettingsResponse update(String callerUserId, String workspaceId, UpdateWorkspaceSettingsRequest request) {
        // Same order as renameWorkspace: access (generic) → ACTIVE → plan write lock.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());

        WorkspaceSettings settings = load(workspaceId);
        if (request.getExtendedEditorPermissions() != null) {
            settings.setExtendedEditorPermissions(request.getExtendedEditorPermissions());
        }
        if (request.getSupervisorReviewEveryRound() != null) {
            settings.setSupervisorReviewEveryRound(request.getSupervisorReviewEveryRound());
        }
        if (request.getAdvanceParentOnOutputsApproved() != null) {
            settings.setAdvanceParentOnOutputsApproved(request.getAdvanceParentOnOutputsApproved());
        }
        if (request.getReopenAfterClientFeedback() != null) {
            settings.setReopenAfterClientFeedback(request.getReopenAfterClientFeedback());
        }
        if (request.getAutoSubmitRevisedVersions() != null) {
            settings.setAutoSubmitRevisedVersions(request.getAutoSubmitRevisedVersions());
        }
        if (request.getClientDownloadPolicy() != null) {
            settings.setClientDownloadPolicy(request.getClientDownloadPolicy());
        }
        settings.setUpdatedById(callerUserId);
        WorkspaceSettings saved = settingsRepository.saveAndFlush(settings);

        // Who can send work to a client is a permission change — logged like one.
        AUDIT_LOG.info("event=WORKSPACE_SETTINGS_UPDATED userId={} workspaceId={} extendedEditorPermissions={} supervisorReviewEveryRound={} "
                        + "advanceParentOnOutputsApproved={} reopenAfterClientFeedback={} autoSubmitRevisedVersions={} "
                        + "clientDownloadPolicy={}",
                callerUserId, workspaceId, saved.isExtendedEditorPermissions(), saved.isSupervisorReviewEveryRound(),
                saved.isAdvanceParentOnOutputsApproved(), saved.isReopenAfterClientFeedback(), saved.isAutoSubmitRevisedVersions(),
                saved.getClientDownloadPolicy());
        try {
            tenantAuditPort.record(workspaceId, workspace.getProfileId(), callerUserId, "workspace.settings_updated",
                    "WorkspaceSettings", workspaceId);
        } catch (RuntimeException e) {
            log.warn("tenant.workspace.audit_write_failed action=workspace.settings_updated workspaceId={}", workspaceId, e);
        }
        return WorkspaceSettingsResponse.from(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public ClientDownloadPolicy clientDownloadPolicy(String workspaceId) {
        return load(workspaceId).getClientDownloadPolicy();
    }

    @Override
    @Transactional(readOnly = true)
    public ReviewPolicy reviewPolicy(String workspaceId) {
        WorkspaceSettings s = load(workspaceId);
        return new ReviewPolicy(s.isExtendedEditorPermissions(), s.isSupervisorReviewEveryRound(),
                s.isAdvanceParentOnOutputsApproved(), s.isReopenAfterClientFeedback(), s.isAutoSubmitRevisedVersions());
    }

    private WorkspaceSettings load(String workspaceId) {
        return settingsRepository.findById(workspaceId).orElseGet(() -> WorkspaceSettings.defaults(workspaceId));
    }
}
