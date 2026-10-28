package xyz.hustlytasker.finance.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * F14 · hình dạng trả về của {@code createInvoiceRecord} (msg#28/#30) và {@code getClientInvoices} (D8).
 * Người xem là admin tài chính (đã qua {@code verifyFinanceAccess}) — khác hẳn
 * {@code PortalSnapshotResponse.PortalInvoice} (DTO khách, whitelist chặt của F09) nên KHÔNG dùng chung:
 * DTO này được phép mang {@code createdBy}/{@code clientDepositDeducted}, thứ khách không bao giờ thấy.
 *
 * <p>Invoice editor (V99): the response now carries every field of the sheet and its lines, so the admin's list can
 * render or re-download any invoice exactly as issued (before, the lines were only known for invoices created in the
 * same browser session). Fields are null on invoices issued before V99 (the readers' defaults apply).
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

    // ---- Invoice editor (V99) ----
    private String title;
    private String dueDateLabel;
    private String poReference;
    private String notes;
    private String terms;
    private String paymentLink;
    private BigDecimal discountPercent;
    private BigDecimal discountAmount;
    private BigDecimal taxPercent;
    private BigDecimal taxAmount;
    /**
     * The "Less Deposit" figure the sheet prints (PDF and portal alike, {@code portal.pdf.InvoiceFigures.printedDeposit}):
     * {@link #clientDepositDeducted} on every invoice since QA R1 VQ-01, the old printed gap on rows before it; 0 = no row.
     */
    private BigDecimal depositApplied;
    /** The currency frozen in the billing snapshot (the symbol/code printed before every figure). */
    private String currency;
    /** The decimals amounts are rounded to for {@link #currency}: 0 for the dong, 2 otherwise. */
    private Integer currencyScale;
    /** The BILL TO block frozen at issue; null on pre-V99 invoices. */
    private PartyResponse billTo;
    /** The issuer block frozen at issue (name from the snapshot's {@code issuerName}). */
    private PartyResponse issuer;
    /** The lines of the sheet in {@code sortOrder}. */
    private List<InvoiceItemResponse> items;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class PartyResponse {
        private String name;
        private String address;
        private String email;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class InvoiceItemResponse {
        private String id;
        private String taskId;
        private String description;
        private Integer quantity;
        private BigDecimal unitPrice;
        private BigDecimal discountPercent;
        private BigDecimal amount;
        private Integer sortOrder;
        /** The heading of the group the line prints under; null = none. */
        private String groupLabel;
    }
}
