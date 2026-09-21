package xyz.hustlytasker.task.dto.response;

import java.time.LocalDateTime;

/**
 * VX-D26: a DOCUMENT task's text as saved (raw HTML — every reader sanitizes it before showing, like task notes),
 * the counter the next save must quote, and who saved it last. {@code canEdit}: workspace admin or the current
 * assignee.
 */
public record TaskDocumentResponse(
        String taskId,
        String html,
        int documentVersion,
        LocalDateTime documentUpdatedAt,
        Person documentUpdatedBy,
        boolean canEdit
) {
    public record Person(String userId, String name, String avatarUrl) {
    }
}
