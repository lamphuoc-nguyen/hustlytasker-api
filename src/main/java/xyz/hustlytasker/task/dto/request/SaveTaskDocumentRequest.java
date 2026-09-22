package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * VX-D26: a DOCUMENT task's text, saved against the {@code documentVersion} the editor started from. Blank = empty
 * document.
 */
public record SaveTaskDocumentRequest(
        @NotNull(message = "html is required") @Size(max = 500_000, message = "Tài liệu tối đa 500.000 ký tự") String html,
        @NotNull(message = "baseVersion is required") @PositiveOrZero Integer baseVersion
) {
}
