package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.request.UpdateWorkspaceSettingsRequest;
import xyz.hustlytasker.tenant.entity.ClientDownloadPolicy;
import xyz.hustlytasker.tenant.dto.response.WorkspaceSettingsResponse;

/**
 * Velox agency settings — a workspace's review policies (V33). Every member reads them (the review page shows what they
 * may do); only workspace ADMIN+ changes them, under the plan write lock. Each save writes one admin-log row per changed
 * setting (none when nothing changed). Automation decisions read the switches through {@link AutomationSwitches}.
 */
public interface WorkspaceSettingsService {

    WorkspaceSettingsResponse get(String callerUserId, String workspaceId);

    WorkspaceSettingsResponse update(String callerUserId, String workspaceId, UpdateWorkspaceSettingsRequest request);

    /** For other modules' guards: the policies in force, defaults when none were saved. No access check — callers have done theirs. */
    ReviewPolicy reviewPolicy(String workspaceId);

    /** VX-R02 — when this workspace's clients may download a deliverable. Same no-access-check contract as above. */
    ClientDownloadPolicy clientDownloadPolicy(String workspaceId);

    record ReviewPolicy(boolean extendedEditorPermissions, boolean supervisorReviewEveryRound,
                        boolean advanceParentOnOutputsApproved, boolean reopenAfterClientFeedback,
                        boolean autoSubmitRevisedVersions) {
    }
}
