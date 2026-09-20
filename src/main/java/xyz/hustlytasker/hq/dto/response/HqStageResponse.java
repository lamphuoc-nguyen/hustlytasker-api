package xyz.hustlytasker.hq.dto.response;

/** A board column. Items come in the board's item list, not nested, so one reorder doesn't reshape the payload. */
public record HqStageResponse(String id, String name, int sortOrder) {
}
