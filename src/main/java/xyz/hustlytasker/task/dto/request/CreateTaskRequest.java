package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;
import xyz.hustlytasker.task.entity.TaskKind;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// B1 (createTask, message #1-10). title bắt buộc (rỗng sau trim() -> "Title is required").
// clientId/assigneeId đều optional ở tầng request, nhưng nếu có phải validate thuộc đúng
// profile/workspace ở service (B1 bước 4) — clientId qua module client (A5), assigneeId qua
// WorkspaceMember. status KHÔNG nằm trong request — service tự suy ra từ có/không assigneeId
// (Phát hiện #3, checklist §2).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateTaskRequest {

    @NotBlank(message = "Title is required")
    @Size(max = 500, message = "Title tối đa 500 ký tự")
    private String title;

    private Integer clientId;

    private String assigneeId;

    private LocalDateTime deadline;

    private String type;

    // VX-D26: media (default), document or parent deliverable — fixed once the task exists.
    private TaskKind kind;

    // F04-11: batch (validateRow) đã chặn tiền âm cho 4 field này, luồng đơn thì chưa — cùng rule,
    // phải áp cùng chỗ, không lệch giữa 2 path (đúng dạng lỗi rule × path của dự án).
    @DecimalMin(value = "0", message = "value không được âm")
    private BigDecimal value;

    @DecimalMin(value = "0", message = "jobPriceUSD không được âm")
    private BigDecimal jobPriceUSD;

    @DecimalMin(value = "0", message = "wageVND không được âm")
    private BigDecimal wageVND;

    @DecimalMin(value = "0", message = "exchangeRate không được âm")
    private BigDecimal exchangeRate;

    private String references;

    private String resources;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesVi;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesEn;

    private String fileLink;

    private String collectFilesLink;
}
