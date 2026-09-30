package xyz.hustlytasker.review.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * V61 — the handoff beside the project file: linked footage (music, graphics, a shoot folder — http(s) only) and notes
 * for whoever picks the edit up. Replaces what was there.
 */
public record SaveTaskHandoffRequest(
        @NotNull(message = "notes is required")
        @Size(max = 20_000, message = "Ghi chú bàn giao tối đa 20.000 ký tự")
        String notes,
        @NotNull(message = "links is required")
        @Size(max = 20, message = "Tối đa 20 link")
        List<@Valid Link> links
) {
    public record Link(
            @Size(max = 120, message = "Tên link tối đa 120 ký tự") String label,
            @NotBlank(message = "Thiếu URL") @Size(max = 2000, message = "URL tối đa 2000 ký tự") String url
    ) {
    }
}
