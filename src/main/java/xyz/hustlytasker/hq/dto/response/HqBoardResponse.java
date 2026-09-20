package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** One HQ board tile. {@code canEdit}: the caller may rename, move or delete it (its creator, or an agency admin). */
public record HqBoardResponse(
        String id,
        String name,
        String description,
        String folderId,
        Person createdBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        /** Cards on the board, across every stage. */
        int itemCount,
        boolean canEdit
) {

    /** Null when the creator's account is gone. */
    public record Person(String id, String name, String avatarUrl) {
    }
}
