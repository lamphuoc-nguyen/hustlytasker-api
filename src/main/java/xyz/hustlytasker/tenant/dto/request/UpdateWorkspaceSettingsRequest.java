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

    // VX-E06 — Media & workflow automations.
    private Boolean advanceParentOnOutputsApproved;

    private Boolean reopenAfterClientFeedback;

    private Boolean autoSubmitRevisedVersions;

    /** VX-R02 — ALWAYS | AFTER_APPROVAL | MANUAL. */
    private ClientDownloadPolicy clientDownloadPolicy;
}
