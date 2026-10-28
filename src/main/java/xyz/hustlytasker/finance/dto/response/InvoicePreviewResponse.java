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
 * ({@code max(0, min(requested, currentDepositBalance, payable))}, {@code totalDue = payable − số đó}) với số dư
 * HIỆN TẠI — form hiển thị dòng cọc bằng {@code expectedDepositDeduction}, KHÔNG bằng {@code requestedDepositDeduction}.
 * Nếu số dư đổi trước khi submit, create clamp lại dưới khoá hàng và có thể trừ ít hơn.
 *
 * <p>Invoice editor (V99): the lines come back as the server computed them (amount = quantity × unit price, net of the line
 * discount, rounded to the currency's scale), with the discount, the tax and the amount payable before the deposit. Without
 * discount or tax {@code amountBeforeDeposit == subtotalAmount}, exactly as before. The editor shows these figures as the
 * source of truth (its own live figures are a forecast). {@link #issues} lists the malformed fields create would refuse —
 * the figures are still computed, since none of them changes a figure.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvoicePreviewResponse {

    private List<PreviewItem> items;
    private BigDecimal subtotalAmount;
    /** The invoice-level discount as a percentage when it was entered that way; null otherwise. */
    private BigDecimal discountPercent;
    /** The invoice-level discount applied (0 = none). */
    private BigDecimal discountAmount;
    /** Tax in percent (0 = no tax line). */
    private BigDecimal taxPercent;
    private BigDecimal taxAmount;
    /** {@code subtotal − discount + tax} — the figure the deposit is capped at. */
    private BigDecimal amountBeforeDeposit;
    private BigDecimal requestedDepositDeduction;
    /** Số dư cọc hiện có TẠI THỜI ĐIỂM preview — không phải cam kết, có thể đổi trước khi submit thật. */
    private BigDecimal currentDepositBalance;
    /** Số cọc create sẽ trừ nếu số dư không đổi — {@code max(0, min(requested, currentDepositBalance, amountBeforeDeposit))}. */
    private BigDecimal expectedDepositDeduction;
    /** {@code amountBeforeDeposit − expectedDepositDeduction}, không âm — cùng số create lưu vào {@code Invoice.totalDue}. */
    private BigDecimal totalDue;
    /**
     * Payroll period round B — the period create would stamp on the invoice: the one asked ({@code payrollPeriodId} of the
     * request), else the one period all the selected tasks share, else null. With its current name.
     */
    private String payrollPeriodId;
    private String payrollPeriodName;

    // ---- Invoice editor (V99) ----
    /** The currency printed before every figure: the request's, else the billing profile's (null = none). */
    private String currency;
    /** The decimals every amount is rounded to for {@link #currency}: 0 for the dong, 2 otherwise. */
    private Integer currencyScale;
    /** The custom invoice number as cleaned (null = the server generates one at create: {@code INV-<year>-<8 HEX>}). */
    private String invoiceNumber;
    /** The issue date create would write (the request's, else the server's now). */
    private java.time.LocalDateTime issueDate;
    /** What the sheet prints when the admin leaves a block blank: the agency's name, the client's name. */
    private String defaultIssuerName;
    private String defaultBillToName;
    /** Selected tasks no line names — claimed (INVOICED) all the same; the editor should say so. Empty without {@code items}. */
    private List<String> unlinedTaskIds;
    /**
     * What create would refuse, in the order it checks them (create raises the first one's code): an unknown billing profile
     * (1209, {@code billingProfileId}), a task of another client family (1212, {@code taskIds}), a malformed field (1633), a
     * due date before the issue date (1631), a custom number already used (1629). Empty = create accepts the sheet,
     * unless something changes meanwhile (the deposit balance, a task claimed by another invoice, the number taken).
     */
    private List<Issue> issues;

    /** One field create would refuse. */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Issue {
        /**
         * The request path: {@code billingProfileId}, {@code taskIds}, {@code invoiceNumber}, {@code paymentLink},
         * {@code currency}, {@code billTo.email}, {@code issuer.email}, {@code issueDate}, {@code dueDate}.
         */
        private String field;
        /** The error code create raises for it (1209, 1212, 1629, 1631, 1633). */
        private int code;
        private String message;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class PreviewItem {
        /** Null for a free line (V99). */
        private String taskId;
        private String description;
        private Integer quantity;
        private BigDecimal unitPrice;
        /** Per-line discount in percent; null = none (V99). */
        private BigDecimal discountPercent;
        /** The line total the server computed: {@code round2(quantity × unitPrice × (1 − discount/100))}. */
        private BigDecimal amount;
        /** Position on the sheet, 0-based (V99). */
        private Integer sortOrder;
        /** The heading of the group the line prints under; null = none (V99). */
        private String groupLabel;
    }
}
