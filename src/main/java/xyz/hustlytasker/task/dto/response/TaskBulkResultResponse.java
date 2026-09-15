package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;

import java.util.List;

// AF F1 — kết quả mọi route bulk. results đúng thứ tự request. ok = true ⇒ version là version MỚI của task (FE sửa tiếp không cần tải
// lại); ok = false ⇒ code/message là ErrorCode mà đường lẻ ném cho task đó (id ngoài workspace ⇒ 1125 như id bịa).
@Data
@Builder
public class TaskBulkResultResponse {

    private int requested;
    private int succeeded;
    private int failed;
    private List<Row> results;

    @Data
    @Builder
    public static class Row {
        private String taskId;
        private boolean ok;
        private Integer version;
        private Integer code;
        private String message;
    }
}
