package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.task.entity.Task;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// Bản rút gọn của TaskResponse cho màn hình danh sách. Vẫn giữ jobPriceUSD/profitVND (không bỏ hẳn
// khỏi shape) vì B5 yêu cầu mask ở MỌI đường trả Task ra ngoài kể cả danh sách — nếu bỏ field khỏi
// đây thì TaskFieldMasker không còn gì để null hoá, thành 1 đường thoát khỏi rule mà không ai nhận ra.
@Data
@Builder
public class TaskListItemResponse {
    private String id;
    private String title;
    private String status;
    private String type;
    private LocalDateTime deadline;
    private String assigneeId;
    private Integer clientId;
    private String workspaceId;
    private BigDecimal jobPriceUSD;
    // TODO(F14): KHÔNG code path nào của F04 ghi cột này — mọi Task do API tạo ra đều mang
    // profitVND = 0. Công thức lợi nhuận là luật tài chính, lấy từ diagram F14 · Finance &
    // invoice chứ không suy đoán ở đây. Cho tới lúc đó đừng hiển thị field này như số thật.
    private BigDecimal profitVND;
    private Boolean isArchived;
    private Boolean isPenalized;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static TaskListItemResponse fromEntity(Task task) {
        return TaskListItemResponse.builder()
                .id(task.getId())
                .title(task.getTitle())
                .status(task.getStatus())
                .type(task.getType())
                .deadline(task.getDeadline())
                .assigneeId(task.getAssigneeId())
                .clientId(task.getClientId())
                .workspaceId(task.getWorkspaceId())
                .jobPriceUSD(task.getJobPriceUSD())
                .profitVND(task.getProfitVND())
                .isArchived(task.getIsArchived())
                .isPenalized(task.getIsPenalized())
                .version(task.getVersion())
                .createdAt(task.getCreatedAt())
                .updatedAt(task.getUpdatedAt())
                .build();
    }
}
