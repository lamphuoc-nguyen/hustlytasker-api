package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskDocumentRevisionRepository;
import xyz.hustlytasker.task.util.TaskSubmissionLookup;

import java.util.List;

/**
 * QA S3B-003 — the review module's answer to {@link TaskSubmissionLookup}: a document has work to review once a revision
 * was frozen (the review page freezes the draft before it submits); every other task once one of its live outputs holds a
 * version whose upload finished.
 */
@Component
@RequiredArgsConstructor
public class TaskSubmissionLookupImpl implements TaskSubmissionLookup {

    /** An upload that finished: still encoding, or ready. UPLOADING may still be abandoned, FAILED is nothing. */
    private static final List<ReviewPipelineStatus> UPLOADED = List.of(ReviewPipelineStatus.PROCESSING, ReviewPipelineStatus.READY);

    private final ReviewVersionRepository versionRepository;
    private final TaskDocumentRevisionRepository documentRevisionRepository;

    @Override
    public boolean hasWorkToReview(Task task) {
        if (task == null || task.getId() == null || task.getWorkspaceId() == null) {
            return false;
        }
        if (task.getKind() == TaskKind.DOCUMENT) {
            return documentRevisionRepository.existsByWorkspaceIdAndTaskId(task.getWorkspaceId(), task.getId());
        }
        return versionRepository.existsUploadedCutOfTask(task.getWorkspaceId(), task.getId(), UPLOADED);
    }
}
