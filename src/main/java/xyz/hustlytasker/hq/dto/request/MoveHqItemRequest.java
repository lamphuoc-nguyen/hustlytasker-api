package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;

/** Drop an item on a stage at {@code position} (0 = top). Past the end lands last. */
public record MoveHqItemRequest(
        @NotBlank(message = "Thiếu cột")
        String stageId,
        @PositiveOrZero(message = "Vị trí không hợp lệ")
        int position
) {
}
