package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;

// C1 (assignTask, message #24-31). Giao task cho 1 assignee cụ thể — admin only.
// Thu hồi (C2, edge13, "unassign hoặc sys-revoke") không có message sequence riêng và không cần
// request body (chỉ xoá assigneeId) — không dùng chung DTO này, thiết kế endpoint đó khi code C2.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AssignTaskRequest {

    @NotBlank(message = "assigneeId không được để trống")
    private String assigneeId;

    // A4: version client đang thấy. Bắt buộc như UpdateTaskStatusRequest — thiếu nó thì CAS chỉ còn
    // cách so với version vừa đọc trong cùng transaction, tức 2 admin giao task cùng lúc sẽ ghi đè
    // nhau im lặng và editor thua cuộc vẫn ôm notification TASK_ASSIGNED của một task không còn là của mình.
    @NotNull(message = "version không được để trống")
    private Integer version;
}
