package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Create or rename an HQ folder. */
public record HqFolderRequest(
        @NotBlank(message = "Tên thư mục không được để trống")
        @Size(max = 80, message = "Tên thư mục tối đa 80 ký tự")
        String name
) {
}
