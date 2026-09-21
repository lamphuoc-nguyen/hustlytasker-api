package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.DocumentCommentRequest;
import xyz.hustlytasker.task.dto.response.DocumentCommentResponse;
import xyz.hustlytasker.task.dto.response.DocumentRevisionResponse;

import java.util.List;

/**
 * VX-E04 — reviewing a Document task: frozen versions of its text, and notes anchored to the words they are about.
 * Reading and writing notes: any member of the task's workspace. Freezing a version and accepting / rejecting a
 * suggestion: the people who may edit the text (workspace admin or the assignee) — commenting and changing the text
 * are different rights.
 */
public interface TaskDocumentReviewService {

    /** Newest first, without the text. */
    List<DocumentRevisionResponse> versions(String callerUserId, String taskId);

    DocumentRevisionResponse version(String callerUserId, String taskId, int number);

    /**
     * Freezes the text as it is now as the next version. When it hasn't changed since the latest version, that one
     * is returned instead of a copy. Refused while the document is empty.
     */
    DocumentRevisionResponse createVersion(String callerUserId, String taskId);

    /** Oldest first, replies included (they carry {@code parentId}). */
    List<DocumentCommentResponse> comments(String callerUserId, String taskId);

    DocumentCommentResponse addComment(String callerUserId, String taskId, DocumentCommentRequest request);

    DocumentCommentResponse setStatus(String callerUserId, String taskId, String commentId, String status);

    /** The author only; its replies go with it. */
    void deleteComment(String callerUserId, String taskId, String commentId);
}
