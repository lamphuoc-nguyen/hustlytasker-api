package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.math.BigDecimal;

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

    /**
     * V108 (deadline time zones) — see API-CONTRACT (QA-OUTPUT/deadline-timezone): ISO-8601 with an offset or Z
     * ({@code "2026-10-29T11:00:00Z"}, {@code "2026-10-29T18:00:00+07:00"}); a value WITHOUT an offset is the old format and
     * is read the old way (Vietnam wall time, {@code T00:00:00} = the whole day). Read by {@code TaskDeadlines.parse}.
     */
    private String deadline;

    /** V108 — an all-day deadline by its date ({@code "2026-10-29"}), instead of {@link #deadline}. */
    private String deadlineDate;

    /** V108 — true = the whole day; with {@link #deadlineDate} it may be omitted. */
    private Boolean deadlineAllDay;

    /** V108 — IANA zone the deadline is set in ("Europe/London"); default the caller's own zone (Vietnam when unset). */
    private String deadlineTimeZone;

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

    // QA R3 VQ-05: wageVND and value are ONE wage (TaskWageFigure) — send one (it sets both) or both equal, else 1601.
    @DecimalMin(value = "0", message = "wageVND không được âm")
    private BigDecimal wageVND;

    @DecimalMin(value = "0", message = "exchangeRate không được âm")
    private BigDecimal exchangeRate;

    private String references;

    private String resources;

    private BulkTaskLinks links;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesVi;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesEn;

    private String fileLink;

    private String collectFilesLink;

    // QA VQ-16: the task's Manager. null/absent = keep, "" (or blank) = clear, an id = set — an active OWNER/ADMIN of the
    // task's workspace, else 1595 TASK_MANAGER_INVALID (only checked when it changes: a form sent back with the current
    // Manager still saves after that person's role changed).
    private String managerId;

    // Payroll period round A (KE-HOACH-KY-LUONG §4.4) — null/absent = keep; an id = move the task to that period
    // (TaskService.setPayrollPeriod's rules: workspace OWNER/ADMIN, the target an OPEN period of the task's workspace — 1603 /
    // 1604 — and the task's current period OPEN or none — 1604). The same id as now = nothing to do, whatever its state (a form
    // sent back unchanged still saves). "" (blank) never clears a period a task has (400); on a task without one it is a no-op.
    private String payrollPeriodId;

    @NotNull(message = "version không được để trống")
    private Integer version;

    /**
     * Whether the request names anything besides {@code payrollPeriodId} (and the version): a PATCH carrying only the period
     * moves the task without a details write (one version step, not two). Keep in sync with the fields above.
     */
    public boolean touchesDetails() {
        return title != null || deadline != null || deadlineDate != null || clearDeadline != null || type != null || value != null
                || jobPriceUSD != null || wageVND != null || exchangeRate != null || references != null || resources != null || links != null
                || notesVi != null || notesEn != null || fileLink != null || collectFilesLink != null || managerId != null;
    }
}
