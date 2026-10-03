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

    /** {@link #revokeForNewHead} for a task already loaded; idempotent — a second call finds nothing left to revoke. */
    public int revoke(String workspaceId, String assetId, Task task) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (task != null && withTheClient(task)) {
            return shareLinkRepository.revokeLiveSharesOfTaskOrContainingAsset(workspaceId, task.getId(), assetId, now);
        }
        return shareLinkRepository.revokeLiveSharesContainingAsset(workspaceId, assetId, now);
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
