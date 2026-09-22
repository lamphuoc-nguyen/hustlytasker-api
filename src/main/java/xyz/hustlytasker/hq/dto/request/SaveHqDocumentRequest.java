package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * Autosave of an item's document. {@code baseVersion} is the {@code documentVersion} the editor started from — if
 * someone saved in between, the save is refused (1378) instead of overwriting them.
 */
public record SaveHqDocumentRequest(
        @NotNull(message = "Thiếu nội dung")
        @Size(max = 200_000, message = "Tài liệu quá dài")
        String html,
        @PositiveOrZero(message = "Phiên bản không hợp lệ")
        int baseVersion
) {
}
