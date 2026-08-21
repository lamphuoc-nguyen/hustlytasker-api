package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.*;

// F05 E1 (returnTask). POST /tasks/{id}/return {version} — A4 note: message #45 dùng task.update
// (không phải updateMany) nên diagram gốc không có version, nhưng returnTask dùng lại casAssign
// nguyên si (A4 chốt) nên bắt buộc có version giống D1, đừng để lúc code mới bịa ra tự đọc version
// (đúng lỗi F04-6).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReturnTaskRequest {

    @NotNull(message = "version không được để trống")
    private Integer version;
}
