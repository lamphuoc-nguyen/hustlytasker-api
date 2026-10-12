package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Set;

/**
 * Spec v2 R5 / V7 (§7.5, §9.1 step 4, AC13) — "a new cut always revokes the client link", in one place for every way a
 * cut becomes an asset's head (Mux READY, an image or PDF completing, a restore, a stack).
 *
 * <p><b>Called in the transaction that moves the head forward</b>, before anything else: until it commits, {@code /r/}
 * would serve the new, unapproved head to whoever holds a live link. Doing it only in the asynchronous READY listener
 * left that window open — and closed it never if the listener failed for good. The listener runs it again (a no-op by
 * then) for the status part of V7.
 *
 * <p>What is revoked:
 * <ul>
 *   <li>always: every live link that holds this cut (a client link, a link copied at A2, a staff-made link);</li>
 *   <li>when the task is with the client (client group, or carrying the "sent to the client" mark) and still open: the
 *       task's own client link as a whole, even when it only holds the task's OTHER outputs — V7 pulls the task back to
 *       A2, so no client may keep the Approve / Request changes buttons of a task that is in internal review again.</li>
 * </ul>
 * A closed task is never rewritten by an event (R1): only the links that would show this cut go.
 */
@Component
@RequiredArgsConstructor
public class ClientLinkRevoker {

    /** {@code Task.clientReview} values that mean "the link has been sent" (V7, decision 2026-10-03). */
    public static final Set<String> SENT_CLIENT_REVIEW = Set.of("AWAITING", "CHANGES", "APPROVED");

    /** The task's client link ({@code SharesServiceImpl.PRIMARY_SHARE_NAME}). */
    private static final String CLIENT_LINK_NAME = "CLIENT_BOARD";

    private final ShareLinkRepository shareLinkRepository;
    private final ReviewAssetRepository assetRepository;
    private final TaskRepository taskRepository;
    private final Clock clock;

    /**
     * The head of {@code assetId} just moved forward: revoke the live links that would now show it. A cut of no task, or
     * one binned meanwhile (§9.1 step 3), revokes nothing.
     *
     * @return links revoked
     */
    public int revokeForNewHead(String workspaceId, String assetId) {
        // A query, not findById: the trash check must read the database, not an entity loaded before a restore.
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId).orElse(null);
        if (asset == null || asset.getTaskId() == null) {
            return 0;
        }
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), workspaceId).orElse(null);
        return revoke(workspaceId, assetId, task);
    }

    /** What a backward head move did: links revoked, and whether V7's status part must run (the task is with the client). */
    public record MovedBack(int linksRevoked, boolean taskWithTheClient) {
        public static final MovedBack NONE = new MovedBack(0, false);
    }

    /**
     * R5 (W3 fix) — the head of {@code assetId} moved BACK: the version the client was sent was binned or split off, and
     * an older cut is the head now — possibly one that was never sent (a v2 rejected internally before v3 went out). While
     * the task is with the client this is V7 like any new head: the client's links go, and the caller bridges the task back
     * to internal review. A task not with the client keeps convention H-2 (a head that only moves back to a cut the team
     * already had is no event): nothing is revoked.
     */
    public MovedBack revokeForMovedBackHead(String workspaceId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId).orElse(null);
        if (asset == null || asset.getTaskId() == null) {
            return MovedBack.NONE;
        }
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), workspaceId).orElse(null);
        if (task == null || !withTheClient(task)) {
            return MovedBack.NONE;
        }
        return new MovedBack(revoke(workspaceId, assetId, task), true);
    }

    /** {@link #revokeForNewHead} for a task already loaded; idempotent — a second call finds nothing left to revoke. */
    public int revoke(String workspaceId, String assetId, Task task) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (task != null && withTheClient(task)) {
            return shareLinkRepository.revokeLiveSharesOfTaskOrContainingAsset(workspaceId, task.getId(), assetId, now);
        }
        return shareLinkRepository.revokeLiveSharesContainingAsset(workspaceId, assetId, now);
    }

    /**
     * 11-12 (W5 review fix): is the task's own client link (its CLIENT_BOARD) among the revoked links holding
     * {@code assetId}? For a task that is not with the client — closed, or never sent but holding a client link copied
     * before W3 — this tells "the client's link died" apart from "a staff share died". Read after the revoke ran.
     */
    public boolean revokedClientLinkHeld(String workspaceId, String taskId, String assetId) {
        return taskId != null && assetId != null && shareLinkRepository.existsRevokedTaskLinkHoldingAsset(workspaceId,
                taskId, CLIENT_LINK_NAME, assetId);
    }

    /** The task is open and with the client: in the client group, or still carrying the "sent" mark (AC12's case). */
    public static boolean withTheClient(Task task) {
        if (Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.TERMINAL.contains(task.getStatus())) {
            return false;
        }
        return TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(task.getStatus())
                || (task.getClientReview() != null && SENT_CLIENT_REVIEW.contains(task.getClientReview()));
    }
}
