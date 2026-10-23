package xyz.hustlytasker.review.dto.response;

import xyz.hustlytasker.review.entity.TaskClientNote;

import java.time.LocalDateTime;

/**
 * UX core-flow B2 — one client note of a task as staff read it ({@code GET /api/v1/tasks/{taskId}/client-notes}).
 *
 * @param source        {@code "PORTAL"} (the only source today)
 * @param body          the note as the client wrote it (sanitized when saved)
 * @param authorLabel   the portal link's client name at the time; null when unknown (back-filled rows)
 * @param assetId       the output the portal showed the client for this task; null when none
 * @param versionId     its version; null when none
 * @param versionNumber that version's number ("v2"); null when none (a link-only task, or a back-filled row)
 * @param createdAt     when the note was saved (server wall time, like every task timestamp)
 */
public record TaskClientNoteResponse(String id, String source, String body, String authorLabel, String assetId,
                                     String versionId, Integer versionNumber, LocalDateTime createdAt) {

    public static TaskClientNoteResponse fromEntity(TaskClientNote note) {
        return new TaskClientNoteResponse(note.getId(), note.getSource(), note.getBody(), note.getAuthorLabel(),
                note.getAssetId(), note.getVersionId(), note.getVersionNumber(), note.getCreatedAt());
    }
}
