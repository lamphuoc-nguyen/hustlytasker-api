package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** A card on a board. {@code canDelete}: its creator, or an agency admin. */
public record HqItemResponse(
        String id,
        String stageId,
        String title,
        String notes,
        HqBoardResponse.Person assignee,
        HqBoardResponse.Person createdBy,
        int sortOrder,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        boolean canDelete
) {
}
