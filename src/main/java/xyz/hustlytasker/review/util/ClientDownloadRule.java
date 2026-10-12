package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.ClientDownloadPolicy;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;

/**
 * VX-R02 — whether a client may download a deliverable, in one place for both client-facing surfaces (the {@code /r/}
 * review link here, the client portal through {@code ClientDownloadAccess}).
 *
 * <p>A task's client link follows the agency's policy; a staff-made link (the Files page, no task behind it) keeps its
 * own {@code allowDownload} / {@code downloadOnlyWhenApproved} flags, which is the only thing those flags still decide.
 *
 * <p>"Approved" means the client said so on either surface: the version's own {@code reviewState} (a decision on the
 * {@code /r/} link) or the task's {@code clientReview} (a decision in the portal) — the latter only for the cuts that were
 * ready when the client approved (see {@link #approved}). The two are written by different paths and never synced.
 */
@Component
@RequiredArgsConstructor
public class ClientDownloadRule {

    /** Why a download is or isn't allowed — the reason is shown to the client, not just a refusal. */
    public enum Outcome {
        ALLOWED,
        /** The link itself has downloads switched off (staff-made links only). */
        OFF,
        /** The agency allows downloads of approved work, and this one isn't approved yet. */
        NEEDS_APPROVAL,
        /** The agency grants downloads per task, and nobody has opened this one. */
        NEEDS_GRANT
    }

    private static final String CLIENT_REVIEW_APPROVED = "APPROVED";

    private final WorkspaceSettingsService workspaceSettingsService;
    private final TaskRepository taskRepository;

    public Outcome forGuestVersion(ShareLink share, ReviewVersion version) {
        if (share.getTaskId() == null) {
            if (!share.isAllowDownload()) {
                return Outcome.OFF;
            }
            return !share.isDownloadOnlyWhenApproved() || approvedVersion(version)
                    ? Outcome.ALLOWED : Outcome.NEEDS_APPROVAL;
        }
        Task task = taskRepository.findById(share.getTaskId()).orElse(null);
        return forTask(share.getWorkspaceId(), task, version);
    }

    public Outcome forTask(String workspaceId, Task task, ReviewVersion version) {
        return switch (workspaceSettingsService.clientDownloadPolicy(workspaceId)) {
            case ALWAYS -> Outcome.ALLOWED;
            case AFTER_APPROVAL -> approved(task, version) ? Outcome.ALLOWED : Outcome.NEEDS_APPROVAL;
            case MANUAL -> task != null && task.isClientDownloadGranted() ? Outcome.ALLOWED : Outcome.NEEDS_GRANT;
        };
    }

    /** The rule for a whole link, for the board the client sees: what could be downloaded there at all. */
    public ClientDownloadPolicy policyFor(String workspaceId) {
        return workspaceSettingsService.clientDownloadPolicy(workspaceId);
    }

    public void require(Outcome outcome) {
        switch (outcome) {
            case ALLOWED -> { }
            case OFF -> throw new AppException(ErrorCode.GUEST_DOWNLOAD_DISABLED);
            case NEEDS_APPROVAL -> throw new AppException(ErrorCode.GUEST_DOWNLOAD_NOT_APPROVED);
            case NEEDS_GRANT -> throw new AppException(ErrorCode.GUEST_DOWNLOAD_NOT_GRANTED);
        }
    }

    /**
     * Approval is of a cut, never of "everything on the task" (principle 3, R5). The version's own decision on
     * {@code /r/} counts as is. The task's mark counts only for what existed when the client gave it: a portal approval
     * ({@code clientReviewedAt}) covers the cuts ready by then — not a cut uploaded afterwards (V7 keeps APPROVED on a
     * closed task, R1), and not a mark from {@code /r/} (no timestamp: there the version's own state is the approval, so
     * a sibling output the client never approved stays locked).
     */
    static boolean approved(Task task, ReviewVersion version) {
        if (approvedVersion(version)) {
            return true;
        }
        if (task == null || version == null || !CLIENT_REVIEW_APPROVED.equals(task.getClientReview())
                || task.getClientReviewedAt() == null || version.getReadyAt() == null) {
            return false;
        }
        return !version.getReadyAt().isAfter(task.getClientReviewedAt());
    }

    private static boolean approvedVersion(ReviewVersion version) {
        return version != null && version.getReviewState() == ReviewState.APPROVED;
    }
}
