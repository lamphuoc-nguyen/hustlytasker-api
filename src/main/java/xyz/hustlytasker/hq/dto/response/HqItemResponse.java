package xyz.hustlytasker.hq.dto.response;

import xyz.hustlytasker.hq.entity.HqField;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** A card on a board. {@code canDelete}: its creator, or an agency admin. */
public record HqItemResponse(
        String id,
        String stageId,
        String title,
        String notes,
        HqBoardResponse.Person assignee,
        HqBoardResponse.Person createdBy,
        int sortOrder,
        LocalDate dueDate,
        /** "Add field" pairs; empty when none. */
        List<HqField> fields,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        boolean canDelete
) {
}
