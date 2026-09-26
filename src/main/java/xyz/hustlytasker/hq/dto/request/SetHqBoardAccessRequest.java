package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotNull;
import xyz.hustlytasker.hq.entity.HqBoardVisibility;

import java.util.List;

/**
 * VX-R14 — the board's access, saved whole: the mode, and (for {@code MEMBERS}) the people named on it. The list
 * replaces whatever was there, so the screen never has to send adds and removes separately and can't half-apply.
 */
public record SetHqBoardAccessRequest(
        @NotNull(message = "Chọn phạm vi của board")
        HqBoardVisibility visibility,
        List<String> memberIds
) {
}
