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
 * con số {@code createInvoiceRecord} sẽ commit (D8's yêu cầu), nhưng KHÔNG mang {@code actualDepositDeduction}
 * — preview không chạm {@code ClientBillingService} (không khoá row, không ghi gì), nên không biết số
 * THỰC sẽ bị clamp thành bao nhiêu tại thời điểm tạo thật; chỉ hiện số dư hiện tại để admin tự ước lượng.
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
    private BigDecimal totalDue;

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
