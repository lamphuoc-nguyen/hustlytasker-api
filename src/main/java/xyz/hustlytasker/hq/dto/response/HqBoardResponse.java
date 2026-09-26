package xyz.hustlytasker.hq.dto.response;

import xyz.hustlytasker.hq.entity.HqBoardVisibility;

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
        boolean canEdit,
        /** VX-R14 — TEAM (everyone on the team) or MEMBERS (a named list, plus agency admins and the creator). */
        HqBoardVisibility visibility,
        /** How many people are named on it; 0 while it is TEAM. */
        int memberCount
) {

    /** Null when the creator's account is gone. */
    public record Person(String id, String name, String avatarUrl) {
    }
}
