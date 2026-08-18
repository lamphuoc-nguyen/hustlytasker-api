package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;

import java.util.List;

// Kết quả B2 (Velox batch). skipped chỉ có phần tử khi request.skipInvalid=true — false thì cả
// batch fail nguyên transaction, không có kết quả một phần để trả.
@Data
@Builder
public class TaskBatchResultResponse {
    private int count;
    private List<String> taskIds;
    private List<SkippedRow> skipped;

    @Data
    @Builder
    public static class SkippedRow {
        private int rowIndex;
        private String reason;
    }
}
