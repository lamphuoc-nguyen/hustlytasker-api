package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import xyz.hustlytasker.task.entity.TaskColumnType;

import java.util.List;

/** A new custom column on a project's task list. {@code options} is only read for {@code SELECT}. */
public record CreateTaskColumnRequest(
        @NotBlank(message = "Tên cột không được để trống")
        @Size(max = 40, message = "Tên cột tối đa 40 ký tự")
        String name,
        @NotNull(message = "Chọn kiểu cột")
        TaskColumnType type,
        List<@Size(max = 40, message = "Mỗi lựa chọn tối đa 40 ký tự") String> options
) {
}
