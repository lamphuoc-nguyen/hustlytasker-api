package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Everything the item page opens with: the item, its board and stages (for the Stage picker), and its document with
 * who saved it last. {@code unannounced}: the document changed since the last "Notify team" (or was never announced).
 */
public record HqItemDetailResponse(
        HqItemResponse item,
        Board board,
        List<HqStageResponse> stages,
        String document,
        int documentVersion,
        LocalDateTime documentUpdatedAt,
        HqBoardResponse.Person documentUpdatedBy,
        LocalDateTime announcedAt,
        HqBoardResponse.Person announcedBy,
        boolean unannounced,
        int commentCount,
        int fileCount
) {

    public record Board(String id, String name) {
    }
}
