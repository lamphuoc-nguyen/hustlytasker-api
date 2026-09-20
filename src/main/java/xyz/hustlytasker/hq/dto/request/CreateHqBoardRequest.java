package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** New HQ board: a name, an optional one-line description, and optionally the folder it goes in. */
public record CreateHqBoardRequest(
        @NotBlank(message = "Tên board không được để trống")
        @Size(max = 120, message = "Tên board tối đa 120 ký tự")
        String name,
        @Size(max = 300, message = "Mô tả tối đa 300 ký tự")
        String description,
        String folderId
) {
}
