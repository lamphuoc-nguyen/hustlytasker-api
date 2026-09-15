package xyz.hustlytasker.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.util.List;

// AF F3 — POST /workspaces/{ws}/tasks/bulk/assign. assigneeId có giá trị ⇒ đường giao lẻ (C1); null ⇒ đường thu hồi lẻ (C2, về chợ).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BulkTaskAssignRequest {

    @NotEmpty(message = "Cần ít nhất 1 task")
    @Size(max = BulkTaskItem.MAX_ITEMS, message = "Tối đa 200 task mỗi lượt")
    @Valid
    private List<BulkTaskItem> items;

    private String assigneeId;
}
