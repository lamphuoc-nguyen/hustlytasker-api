package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.task.entity.RawFootageDisplayType;
import xyz.hustlytasker.task.entity.TaskRawFootage;

import java.time.LocalDateTime;
import java.util.Map;

// B3 (Bước 8 bước 5). manualGraph trả về dạng Map<String,Object> cho client, không phải chuỗi JSON
// thô (A9: cột lưu String, nhưng đó là chi tiết lưu trữ — không nên rò ra tầng response). Việc
// deserialize String -> Map cần ObjectMapper (bean Spring), nên KHÔNG làm trong 1 static fromEntity()
// như TaskResponse — service tự parse rồi truyền Map vào builder ở đây.
@Data
@Builder
public class TaskRawFootageResponse {
    private String id;
    private String taskId;
    private RawFootageDisplayType displayType;
    private Map<String, Object> manualGraph;
    private String sourceFolderUrl;
    private LocalDateTime scannedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static TaskRawFootageResponse fromEntity(TaskRawFootage entity, Map<String, Object> manualGraph) {
        return TaskRawFootageResponse.builder()
                .id(entity.getId())
                .taskId(entity.getTaskId())
                .displayType(entity.getDisplayType())
                .manualGraph(manualGraph)
                .sourceFolderUrl(entity.getSourceFolderUrl())
                .scannedAt(entity.getScannedAt())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
