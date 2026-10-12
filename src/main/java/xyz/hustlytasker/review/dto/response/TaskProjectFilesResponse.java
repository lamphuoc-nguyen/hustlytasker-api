package xyz.hustlytasker.review.dto.response;

import java.time.LocalDateTime;
import java.util.List;

/**
 * V61 — the task view's "Project file" tab: the backed-up project files (newest — the current one — first), the linked
 * footage and the handoff notes. {@code canEdit}: workspace admin or the task's assignee.
 */
public record TaskProjectFilesResponse(
        List<File> files,
        String notes,
        List<Link> links,
        LocalDateTime handoffUpdatedAt,
        /** A workspace member's user id — the page names people from its own member list. */
        String handoffUpdatedById,
        boolean canEdit
) {
    public record File(
            String id,
            String fileName,
            String contentType,
            long sizeBytes,
            String uploadedById,
            LocalDateTime createdAt,
            /** The newest READY file; the rest are backups. */
            boolean current,
            boolean canDelete
    ) {
    }

    public record Link(String label, String url) {
    }
}
