package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;

// AF F1 (D-AF-6): một dòng của mọi request bulk. version bắt buộc — cùng hợp đồng CAS A4 của đường lẻ: client gửi version mình đang
// thấy cho TỪNG task, không phải server đọc lại rồi so với chính nó.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BulkTaskItem {

    // D-AF-25: trần số dòng mỗi lượt — dùng trong @Size của cả ba request.
    public static final int MAX_ITEMS = 200;

    @NotBlank(message = "taskId không được để trống")
    private String taskId;

    @NotNull(message = "version không được để trống")
    private Integer version;
}
