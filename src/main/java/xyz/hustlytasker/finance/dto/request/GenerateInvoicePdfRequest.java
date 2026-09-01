package xyz.hustlytasker.finance.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
 * F14 msg#31-40 — body của {@code POST /api/v1/finance/invoices/generate-pdf}. Nhận thẳng một pdfPayload
 * từ request, KHÔNG đọc {@code Invoice} nào (checklist §3 cụm 3: "path này KHÔNG đọc Invoice.filePath").
 *
 * <p>msg#34 {@code [Thiếu invoiceNumber / items / totalDue]} → 400 — ba trường này bean-validate ĐỦ để
 * bean validation tự chặn (không mint {@code ErrorCode} riêng, đúng nguyên tắc F12 B-2 "chỉ mint mã cho
 * nhánh bean validation không tự chặn được"). {@code subtotal}/{@code billing} không nằm trong ba trường
 * diagram liệt kê nên để nullable — renderer tự xử null (bỏ trống dòng, không lỗi).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GenerateInvoicePdfRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    @NotBlank(message = "invoiceNumber không được để trống")
    private String invoiceNumber;

    private LocalDateTime issueDate;

    private LocalDateTime dueDate;

    private BigDecimal subtotal;

    @NotNull(message = "totalDue không được để trống")
    private BigDecimal totalDue;

    private String currency;

    @Valid
    private BillingPayload billing;

    @NotEmpty(message = "Phải có ít nhất 1 item")
    @Valid
    private List<ItemPayload> items;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class BillingPayload {
        private String beneficiaryName;
        private String bankName;
        private String accountNumber;
        private String swiftCode;
        private String address;
        private String currency;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ItemPayload {
        private String description;
        private Integer quantity;
        private BigDecimal unitPrice;
        private BigDecimal amount;
    }
}
