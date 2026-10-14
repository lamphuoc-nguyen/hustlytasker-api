package xyz.hustlytasker.finance.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;

/**
 * F14 D8 — {@code calculateInvoicePreview}, không có sequence coverage. Hình dạng cố ý PHẲNG, đúng những
 * con số {@code createInvoiceRecord} sẽ commit (D8's yêu cầu). Preview không chạm {@code ClientBillingService}
 * (không khoá row, không ghi gì).
 *
 * <p>QA R1 VQ-01 (2026-10-09): {@link #expectedDepositDeduction} và {@link #totalDue} dùng CÙNG công thức create lưu
 * ({@code max(0, min(requested, currentDepositBalance, subtotal))}, {@code totalDue = subtotal − số đó}) với số dư
 * HIỆN TẠI — form hiển thị dòng cọc bằng {@code expectedDepositDeduction}, KHÔNG bằng {@code requestedDepositDeduction}.
 * Nếu số dư đổi trước khi submit, create clamp lại dưới khoá hàng và có thể trừ ít hơn.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvoicePreviewResponse {

    private List<PreviewItem> items;
    private BigDecimal subtotalAmount;
    private BigDecimal requestedDepositDeduction;
    /** Số dư cọc hiện có TẠI THỜI ĐIỂM preview — không phải cam kết, có thể đổi trước khi submit thật. */
    private BigDecimal currentDepositBalance;
    /** Số cọc create sẽ trừ nếu số dư không đổi — {@code max(0, min(requested, currentDepositBalance, subtotal))}. */
    private BigDecimal expectedDepositDeduction;
    /** {@code subtotalAmount − expectedDepositDeduction}, không âm — cùng số create lưu vào {@code Invoice.totalDue}. */
    private BigDecimal totalDue;
    /**
     * Payroll period round B — the period create would stamp on the invoice: the one asked ({@code payrollPeriodId} of the
     * request), else the one period all the selected tasks share, else null. With its current name.
     */
    private String payrollPeriodId;
    private String payrollPeriodName;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class PreviewItem {
        private String taskId;
        private String description;
        private Integer quantity;
        private BigDecimal unitPrice;
        private BigDecimal amount;
    }
}
