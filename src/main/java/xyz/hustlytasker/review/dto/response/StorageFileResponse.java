package xyz.hustlytasker.review.dto.response;

import xyz.hustlytasker.review.entity.ReviewMediaKind;

import java.time.LocalDateTime;

/**
 * One file found by the Storage finder: its current version, what it takes up in total (every live version), and
 * where it comes from — the project (client) and task it belongs to — so cleanup decisions don't need the task open.
 */
public record StorageFileResponse(
        String assetId,
        String name,
        ReviewMediaKind mediaKind,
        /** DELIVERABLE (on a task) or RAW_SOURCE (on none). */
        String category,
        Integer versionNumber,
        int versionCount,
        /** The current version's size. */
        long sizeBytes,
        /** Every live version together — what deleting the file would free. */
        long totalBytes,
        String folderId,
        String clientId,
        String clientName,
        String taskId,
        String taskTitle,
        LocalDateTime updatedAt
) {
}
