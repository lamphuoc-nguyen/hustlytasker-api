package xyz.hustlytasker.task.util;

import xyz.hustlytasker.task.entity.Task;

/**
 * QA S3B-003 — "does this task hold work to review?", asked before the task's editor hands it in
 * ({@code TaskTransitionGuard#ensureHasSubmission}). The cuts are the review module's ({@code ReviewAsset} /
 * {@code ReviewVersion}); {@code review} already depends on {@code task}, so {@code task} declares the question and
 * {@code review} answers it — the {@link ClientLinkLookup} shape, no cycle.
 */
public interface TaskSubmissionLookup {

    /**
     * A video or parent task: at least one live output whose upload finished (processing or ready; a failed or still
     * uploading version is not work yet). A document: at least one frozen revision. Never looks at links — the guard
     * reads the task's delivery link itself.
     */
    boolean hasWorkToReview(Task task);
}
