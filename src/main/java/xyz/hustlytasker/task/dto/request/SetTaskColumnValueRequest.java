package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.Size;

/** One task's value for one column. Null or blank clears it — the row is deleted rather than stored empty. */
public record SetTaskColumnValueRequest(
        @Size(max = 500, message = "Giá trị tối đa 500 ký tự")
        String value
) {
}
