package xyz.hustlytasker.finance.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * F14 msg#14-15 — body của {@code createInvoiceRecord} (cụm 2). <b>Dùng CHUNG cho cả
 * {@code calculateInvoicePreview}</b> (D8: "phải trả về đúng những con số createInvoiceRecord sẽ commit") —
 * hai endpoint đọc CÙNG một request, tránh hai hình dạng lệch nhau cho cùng một phép tính.
 *
 * <p>{@code taskIds} là tập task ĐÃ chọn từ kết quả {@code getUnbilledTasks} (msg#8) — service tự đọc lại
 * {@code jobPriceUSD}/{@code description} từ {@code Task}, KHÔNG nhận số tiền dòng nào từ client (khác
 * F13's {@code ConfirmPaymentRequest}, nơi client tự gửi số đã tính — ở đây nguồn sự thật là {@code Task}
 * đã tồn tại sẵn trong DB, tính lại phía server tránh một admin sửa tay số tiền dòng qua DevTools).
 *
 * <p>{@code requestedDepositDeduction} là số YÊU CẦU trừ cọc, có thể vượt số dư thật — service clamp qua
 * {@code ClientBillingService.deductForInvoice} (D5), số THỰC trừ mới là số ghi vào
 * {@code Invoice.clientDepositDeducted}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateInvoiceRequest {

    @NotNull(message = "clientId không được để trống")
    private Integer clientId;

    @NotEmpty(message = "Phải chọn ít nhất 1 task")
    private List<String> taskIds;

    @NotNull(message = "billingProfileId không được để trống")
    private String billingProfileId;

    @NotNull(message = "requestedDepositDeduction không được để trống")
    @DecimalMin(value = "0", message = "requestedDepositDeduction không được âm")
    private BigDecimal requestedDepositDeduction;

    private LocalDateTime dueDate;

    /**
     * Giai đoạn C — KHÔNG có trong diagram (msg#29 chỉ ghi "sendEmail invoiceCreated" không nói nguồn
     * địa chỉ). {@code Client} không map cột email nào (§0 entity — chỉ id/name/profileId/status/...);
     * ba thư client-facing khác của dự án ({@code sendPortalNotifyPin} v.v.) đọc từ
     * {@code ClientPortalSubscription}/{@code GuestSubscription}, hai bảng {@code finance} không có quyền
     * đọc. Vì vậy admin tự nhập email lúc tạo hoá đơn (tuỳ chọn) — bỏ trống thì msg#29 không gửi gì, một
     * best-effort thật sự chứ không phải lỗi.
     */
    private String clientEmail;

    /**
     * Payroll period round B (KE-HOACH-KY-LUONG §2.5/§4.6) — optional: the period this invoice bills. Absent/blank = no
     * period asked: the invoice then gets the one period ALL its tasks share, else none. Named: a period of THIS workspace
     * (any status — a closed period is billed too; unknown or another workspace's → 1603), and every task must be in it
     * (1608 {@code FINANCE_TASK_PERIOD_MISMATCH}, checked by the preview, by create and again by the atomic claim).
     */
    private String payrollPeriodId;
}
