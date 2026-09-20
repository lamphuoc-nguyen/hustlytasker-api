package xyz.hustlytasker.hq.dto.response;

import java.util.List;

/** A board with its stages (left to right) and items (each carrying its stage and position). */
public record HqBoardContentResponse(HqBoardResponse board, List<HqStageResponse> stages, List<HqItemResponse> items) {
}
