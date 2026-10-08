package xyz.hustlytasker.hq.dto.response;

/** VX-E20 — a file on the board's Files tab, with the item it's attached to (files live on items, not on boards). */
public record HqBoardFileResponse(HqFileResponse file, String itemId, String itemTitle) {
}
