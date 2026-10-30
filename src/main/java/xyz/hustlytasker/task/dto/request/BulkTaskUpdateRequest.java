package xyz.hustlytasker.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.math.BigDecimal;
import java.util.List;

// AF F4 — POST /workspaces/{ws}/tasks/bulk/update. Cùng ngữ nghĩa UpdateTaskRequest: null = giữ nguyên. Cố ý KHÔNG có:
//  - title: hệ cũ không sửa tiêu đề hàng loạt, và đặt cùng một tiêu đề cho cả lô không phải thao tác có nghĩa;
//  - resources/references nguyên khối: ghi một chuỗi đóng gói lên cả lô là ghi đè link riêng của từng task — đi qua `links` (D-AF-23).
// Ngưỡng @DecimalMin chép đúng UpdateTaskRequest: hai đường ghi tiền vào Task không được có hai giới hạn.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BulkTaskUpdateRequest {

    @NotEmpty(message = "Cần ít nhất 1 task")
    @Size(max = BulkTaskItem.MAX_ITEMS, message = "Tối đa 200 task mỗi lượt")
    @Valid
    private List<BulkTaskItem> items;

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

    private String type;

    @DecimalMin(value = "0", message = "value không được âm")
    private BigDecimal value;

    @DecimalMin(value = "0", message = "jobPriceUSD không được âm")
    private BigDecimal jobPriceUSD;

    // QA R3 VQ-05: wageVND and value are ONE wage (TaskWageFigure) — send one (it sets both) or both equal, else 1601.
    @DecimalMin(value = "0", message = "wageVND không được âm")
    private BigDecimal wageVND;

    @DecimalMin(value = "0", message = "exchangeRate không được âm")
    private BigDecimal exchangeRate;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesVi;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesEn;

    private String fileLink;

    private String collectFilesLink;

    @Valid
    private BulkTaskLinks links;

    // Payroll period round A (§4.4) — move every task to this OPEN period (UpdateTaskRequest.payrollPeriodId per row: 1603/1604,
    // and a task in a LOCKED/CLOSED period stays, 1604). The web's "Move to period" uses POST .../tasks/bulk/period; this
    // field is for MCP bulk_update.
    private String payrollPeriodId;

    /** Có ít nhất một trường thường (ngoài {@code links}) được gửi. */
    public boolean hasPlainField() {
        return deadline != null || deadlineDate != null || type != null || value != null || jobPriceUSD != null || wageVND != null
                || exchangeRate != null || notesVi != null || notesEn != null || fileLink != null || collectFilesLink != null
                || payrollPeriodId != null;
    }
}
