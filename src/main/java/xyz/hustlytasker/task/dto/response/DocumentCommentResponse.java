package xyz.hustlytasker.task.dto.response;

import java.time.LocalDateTime;

/**
 * VX-E04 — a note on a Document task with its anchor (see {@code TaskDocumentComment}). The {@code can*} flags are the
 * server's answer for the caller: resolve/reopen (author or someone who may edit the text), decide a suggestion
 * (someone who may edit the text), delete (author).
 */
public record DocumentCommentResponse(
        String id,
        String parentId,
        String kind,
        int revision,
        String quote,
        String quotePrefix,
        String quoteSuffix,
        Integer quoteStart,
        String suggestion,
        String body,
        String status,
        TaskDocumentResponse.Person author,
        TaskDocumentResponse.Person resolvedBy,
        LocalDateTime resolvedAt,
        LocalDateTime createdAt,
        boolean canResolve,
        boolean canDecide,
        boolean canDelete
) {
}
