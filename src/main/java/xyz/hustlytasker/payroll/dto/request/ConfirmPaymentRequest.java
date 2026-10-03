package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Body của {@code POST /api/v1/workspaces/{workspaceId}/payroll/payments} (msg#30/31).
 * {@code month}/{@code year} KHÔNG nằm trong request — luôn suy từ {@code Workspace.cycleMonth}/
 * {@code cycleYear} phía server (§0 schema-facts: "Derive them server-side from the workspace, never
 * from a request").
 *
 * <p><b>D4 — {@code baseSalary}/{@code bonus}/{@code totalAmount} là số client gửi lên</b>, không phải
 * server tự tính (không có nơi nào trong repo này tổng {@code wageVND} theo editor/cycle hôm nay). Riêng
 * {@code bonus} được service đối chiếu với {@code MonthlyBonus} đã tính của cycle
 * ({@code PAYROLL_BONUS_MISMATCH}) — client không tự chọn được tiền thưởng.
 * {@code @DecimalMin("0")} là validation DUY NHẤT ở tầng bean; kiểm tra chéo
 * "total ≠ base + bonus" (msg#37, {@code PAYROLL_AMOUNT_INVALID}) là việc của service vì
 * {@code @DecimalMin}/{@code @DecimalMax} không diễn đạt được ràng buộc giữa nhiều field.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ConfirmPaymentRequest {

    @NotBlank(message = "userId không được để trống")
    private String userId;

    @NotNull(message = "baseSalary không được để trống")
    @DecimalMin(value = "0", message = "baseSalary không được âm")
    private BigDecimal baseSalary;

    @NotNull(message = "bonus không được để trống")
    @DecimalMin(value = "0", message = "bonus không được âm")
    private BigDecimal bonus;

    @NotNull(message = "totalAmount không được để trống")
    @DecimalMin(value = "0", message = "totalAmount không được âm")
    private BigDecimal totalAmount;

    /**
     * V65 — tuỳ chọn. Tiền thật sự chi: đơn vị (mặc định = tiền nhận lương đã chọn của thành viên, không có thì VND) và
     * số tiền theo đơn vị đó (mặc định = totalAmount quy đổi theo tỉ giá hiện tại). Ba số ở trên vẫn tính bằng VND.
     */
    private String payoutCurrency;

    @DecimalMin(value = "0", message = "payoutAmount không được âm")
    private BigDecimal payoutAmount;
}
