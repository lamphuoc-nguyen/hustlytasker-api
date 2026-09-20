package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** New item on a stage. The title is required — an HQ board shouldn't collect "Untitled" rows nobody named. */
public record CreateHqItemRequest(
        @NotBlank(message = "Thiếu cột")
        String stageId,
        @NotBlank(message = "Tên item không được để trống")
        @Size(max = 200, message = "Tên item tối đa 200 ký tự")
        String title,
        @Size(max = 5000, message = "Ghi chú tối đa 5000 ký tự")
        String notes,
        String assigneeId
) {
}
