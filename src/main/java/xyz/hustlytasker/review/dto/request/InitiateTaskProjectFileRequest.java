package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * V61 — asks for an upload ticket for a task's project file. {@code sizeBytes} is checked against the cap and the plan's
 * storage before any byte moves.
 */
public record InitiateTaskProjectFileRequest(
        @NotBlank(message = "Thiếu tên file")
        @Size(max = 255, message = "Tên file tối đa 255 ký tự")
        String fileName,
        @Size(max = 200, message = "Content-Type không hợp lệ")
        String contentType,
        @Positive(message = "Kích thước file không hợp lệ")
        long sizeBytes
) {
}
