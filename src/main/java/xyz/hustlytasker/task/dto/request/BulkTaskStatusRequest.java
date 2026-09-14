package xyz.hustlytasker.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.util.List;

// AF F2 — POST /workspaces/{ws}/tasks/bulk/status. status = "Đã huỷ" chính là xoá hàng loạt (D-AF-21). Không nhận productLink: nộp bài
// (Đang thực hiện → Revision) là việc của từng editor, dòng thiếu link nhận 1136 như đường lẻ.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BulkTaskStatusRequest {

    @NotEmpty(message = "Cần ít nhất 1 task")
    @Size(max = BulkTaskItem.MAX_ITEMS, message = "Tối đa 200 task mỗi lượt")
    @Valid
    private List<BulkTaskItem> items;

    @NotBlank(message = "status không được để trống")
    private String status;

    private String notes;
}
