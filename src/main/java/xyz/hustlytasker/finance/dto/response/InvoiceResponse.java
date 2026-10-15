package xyz.hustlytasker.finance.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F14 · hình dạng trả về của {@code createInvoiceRecord} (msg#28/#30) và {@code getClientInvoices} (D8).
 * Người xem là admin tài chính (đã qua {@code verifyFinanceAccess}) — khác hẳn
 * {@code PortalSnapshotResponse.PortalInvoice} (DTO khách, whitelist chặt của F09) nên KHÔNG dùng chung:
 * DTO này được phép mang {@code createdBy}/{@code clientDepositDeducted}, thứ khách không bao giờ thấy.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvoiceResponse {

    private String id;
    private String invoiceNumber;
    private Integer clientId;
    private String workspaceId;
    private String createdBy;
    private LocalDateTime issueDate;
    private LocalDateTime dueDate;
    private BigDecimal subtotalAmount;
    private BigDecimal depositDeducted;
    private BigDecimal clientDepositDeducted;
    private BigDecimal totalDue;
    private String status;
    /** Payroll period round B (V85) — the period this invoice bills; null = none. */
    private String payrollPeriodId;
    /** The period's current name (a label: renaming the period renames it here); null when {@link #payrollPeriodId} is. */
    private String payrollPeriodName;
}
