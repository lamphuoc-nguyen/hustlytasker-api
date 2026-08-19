package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// Sửa thông tin task (title/deadline/giá/ghi chú...) — KHÔNG đổi status/assignee, 2 việc đó có
// endpoint riêng (D1, C1/C2) với guard riêng. Mọi field null = giữ nguyên giá trị cũ (partial update).
// version bắt buộc, cùng lý do UpdateTaskStatusRequest — mọi mutation Task đều qua CAS (A4).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateTaskRequest {

    @Size(max = 500, message = "Title tối đa 500 ký tự")
    private String title;

    private LocalDateTime deadline;

    private String type;

    private BigDecimal value;

    private BigDecimal jobPriceUSD;

    private BigDecimal wageVND;

    private BigDecimal exchangeRate;

    private String references;

    private String resources;

    private String notesVi;

    private String notesEn;

    private String fileLink;

    private String collectFilesLink;

    @NotNull(message = "version không được để trống")
    private Integer version;
}
