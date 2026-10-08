package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Rename a column, or change a SELECT's options. The type is missing on purpose — it is fixed at creation, because
 * changing it would reinterpret every value already stored under the column.
 */
public record UpdateTaskColumnRequest(
        @NotBlank(message = "Tên cột không được để trống")
        @Size(max = 40, message = "Tên cột tối đa 40 ký tự")
        String name,
        List<@Size(max = 40, message = "Mỗi lựa chọn tối đa 40 ký tự") String> options
) {
}
