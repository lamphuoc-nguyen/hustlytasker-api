package xyz.hustlytasker.finance.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * F14 msg#41-42 — body của {@code recordPayment(clientId, amount, invoiceId?, workspaceId)} (cụm 4).
 * {@code workspaceId} KHÔNG nằm trong body — lấy từ path, đúng khuôn mọi action khác của module này
 * (checklist §0: "verifyWorkspaceAccess(ADMIN)" ăn theo {@code workspaceId} của path, không phải body).
 *
 * <p>{@code invoiceId} nullable — msg#42 chính diagram viết {@code invoiceId?}: một payment không nhất
 * thiết gắn hoá đơn nào (khách trả cọc trước khi có invoice). {@code @DecimalMin} chặn {@code amount <= 0}
 * ở tầng bean — msg#46's nhánh alt ("amount không hợp lệ") vì vậy không cần chạm tới service để bắt lỗi
 * này (khác {@code FINANCE_INVALID_PAYMENT_AMOUNT}, dành cho nhánh mà bean validation không tự chặn được
 * nếu validation ở đây bị bỏ qua ở một call site khác — cùng nguyên tắc F12 B-2).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RecordPaymentRequest {

    @NotNull(message = "clientId không được để trống")
    private Integer clientId;

    @NotNull(message = "amount không được để trống")
    @DecimalMin(value = "0.01", message = "amount phải lớn hơn 0")
    private BigDecimal amount;

    private String invoiceId;

    private String method;

    private String note;
}
