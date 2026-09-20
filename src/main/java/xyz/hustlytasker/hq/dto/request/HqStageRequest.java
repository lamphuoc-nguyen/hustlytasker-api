package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Create or rename a stage. */
public record HqStageRequest(
        @NotBlank(message = "Tên cột không được để trống")
        @Size(max = 60, message = "Tên cột tối đa 60 ký tự")
        String name
) {
}
