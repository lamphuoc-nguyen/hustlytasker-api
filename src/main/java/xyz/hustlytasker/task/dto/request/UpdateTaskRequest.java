package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.DecimalMin;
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

    // null ở trên nghĩa là "giữ nguyên" (partial update), nên xoá deadline cần cờ riêng: true = bỏ deadline, bỏ qua
    // field deadline. Thiếu cờ này nút "Clear" ở danh sách task và ở chi tiết task gửi null rồi deadline vẫn còn.
    private Boolean clearDeadline;

    private String type;

    // Cùng ngưỡng với CreateTaskRequest (F04-11) và validateRow của batch: 3 đường ghi tiền vào
    // Task phải chặn số âm như nhau. Đường này build sau bảng G2 nên bị bỏ sót đúng một vòng —
    // cùng dạng rule × path mà chính F04-11 đã vá ở luồng tạo đơn.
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

    @NotNull(message = "version không được để trống")
    private Integer version;
}
