package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.*;

// F05 D1 (claimTask). POST /tasks/{id}/claim {version} — A4/A2: CAS thủ công, version bắt buộc như
// mọi endpoint đổi Task khác (AssignTaskRequest/UpdateTaskStatusRequest), không tự đọc version trong
// cùng transaction (F04-6 đã dạy: làm vậy thì CAS gần như không bao giờ fail được).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClaimTaskRequest {

    @NotNull(message = "version không được để trống")
    private Integer version;
}
