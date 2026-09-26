package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * New HQ board: a name, an optional one-line description, and optionally the folder it goes in.
 *
 * <p>VX-R13: {@code stages} lets the create screen start a board with its own columns instead of the default three.
 * Tên cột thôi — không có item nào được tạo sẵn, và cột nào cũng đổi tên/xoá được như bình thường.
 */
public record CreateHqBoardRequest(
        @NotBlank(message = "Tên board không được để trống")
        @Size(max = 120, message = "Tên board tối đa 120 ký tự")
        String name,
        @Size(max = 300, message = "Mô tả tối đa 300 ký tự")
        String description,
        String folderId,
        List<@Size(max = 60, message = "Tên cột tối đa 60 ký tự") String> stages
) {
}
