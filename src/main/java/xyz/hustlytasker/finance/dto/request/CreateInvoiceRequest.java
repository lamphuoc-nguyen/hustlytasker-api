package xyz.hustlytasker.finance.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
 * <p>{@code taskIds} là tập task ĐÃ chọn từ kết quả {@code getUnbilledTasks} (msg#8) — the tasks the invoice claims.
 *
 * <p><b>Invoice editor (2026-10-17, V99) — the sheet is edited by the admin.</b> Until now the service read every line's
 * description and price from the {@code Task} and accepted no figure from the client (an anti-tampering choice of Giai đoạn C).
 * The editor lets the admin write the lines of the sheet, so {@link #items} now carries them: description, quantity, unit
 * price and a per-line discount, task-sourced or free. The server still owns every money figure: it recomputes each line's
 * amount, the subtotal, the discount, the tax, the deposit cap and the total due from those inputs, and the preview endpoint
 * returns exactly what create will commit. {@code items == null} keeps the pre-editor behaviour: one line per task at the
 * task's price (every existing caller and test). Who may send this request has not changed (workspace ADMIN with
 * VIEW_MONEY): an admin who can issue an invoice can already edit the task prices it would read.
 *
 * <p>{@code requestedDepositDeduction} là số YÊU CẦU trừ cọc, có thể vượt số dư thật — service clamp qua
 * {@code ClientBillingService.deductForInvoice} (D5), số THỰC trừ mới là số ghi vào
 * {@code Invoice.clientDepositDeducted}. Since the editor the cap is the amount payable before the deposit
 * ({@code subtotal − discount + tax}); without discount or tax that is the subtotal, as before.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateInvoiceRequest {

    /** Longest text the sheet prints in one line (title, labels, names). */
    public static final int SHORT_TEXT = 120;
    /** Longest multi-line text block (address, notes, terms). */
    public static final int LONG_TEXT = 2000;
    /** Longest line description. */
    public static final int DESCRIPTION_TEXT = 500;
    /** The most lines one invoice carries. */
    public static final int MAX_LINES = 200;
    /** The largest unit price / discount amount accepted (a sanity bound, far above any real invoice). */
    public static final String MAX_MONEY = "1000000000000";
    /**
     * Final review 2026-10-19 — the most decimals a money or percent input may carry (the database keeps 30). Bean
     * validation compares magnitudes only, so without a bound on the digits a short literal such as {@code 1E-999999999}
     * passed it and made the arithmetic build a number with a billion digits (minutes of CPU, hundreds of MB per field).
     * 30 decimals still accept any number a browser serialises (a double prints at most 17 significant digits).
     */
    public static final int MAX_DECIMALS = 30;

    @NotNull(message = "clientId không được để trống")
    private Integer clientId;

    /**
     * The tasks this invoice claims (each becomes INVOICED and points at the invoice). Required before the editor; since the
     * editor an invoice of free lines only sends none (or an empty list) — but then {@link #items} must carry at least one
     * line (1628).
     */
    private List<String> taskIds;

    @NotNull(message = "billingProfileId không được để trống")
    private String billingProfileId;

    @NotNull(message = "requestedDepositDeduction không được để trống")
    @DecimalMin(value = "0", message = "requestedDepositDeduction không được âm")
    @Digits(integer = 13, fraction = MAX_DECIMALS, message = "requestedDepositDeduction không hợp lệ")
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
    @Size(max = 254)
    private String clientEmail;

    /**
     * Payroll period round B (KE-HOACH-KY-LUONG §2.5/§4.6) — optional: the period this invoice bills. Absent/blank = no
     * period asked: the invoice then gets the one period ALL its tasks share, else none. Named: a period of THIS workspace
     * (any status — a closed period is billed too; unknown or another workspace's → 1603), and every task must be in it
     * (1608 {@code FINANCE_TASK_PERIOD_MISMATCH}, checked by the preview, by create and again by the atomic claim).
     */
    private String payrollPeriodId;

    // ---- Invoice editor (V99) ----------------------------------------------------------------------------------------

    /**
     * The lines of the sheet, in order. {@code null} = the pre-editor behaviour (one line per task, at the task's price).
     * A line's {@code taskId} must be one of {@link #taskIds} (1630); a task of {@link #taskIds} with no line of its own is
     * still claimed (several tasks billed by one line). At least one line in all (1628), at most {@value #MAX_LINES}.
     */
    @Valid
    @Size(max = MAX_LINES, message = "Tối đa 200 dòng")
    private List<LineItem> items;

    /** A custom invoice number; blank = the server generates one ({@code INV-<year>-<8 HEX>}). Global uniqueness: 1629. */
    @Size(max = 40)
    private String invoiceNumber;

    /** The heading of the sheet; blank = "INVOICE". */
    @Size(max = SHORT_TEXT)
    private String title;

    /**
     * The issue date printed on the sheet (and the date the invoice list sorts by); null = now. At most a year before or
     * after today (1633); the due date may not be before it (1631). The monthly invoice quota counts the invoice in the
     * month it was CREATED as well, so a back-dated invoice never escapes it.
     */
    private LocalDateTime issueDate;

    /** The label next to the due date; blank = "DUE DATE". */
    @Size(max = SHORT_TEXT)
    private String dueDateLabel;

    @Size(max = SHORT_TEXT)
    private String poReference;

    @Size(max = LONG_TEXT)
    private String notes;

    @Size(max = LONG_TEXT)
    private String terms;

    /** An http(s) URL printed (and linked) with the payment information; anything else is 1633. */
    @Size(max = 500)
    private String paymentLink;

    /**
     * The invoice-level discount, as a percentage of the subtotal (0-100). When set (and not 0) it wins over
     * {@link #discountAmount} and the amount applied is {@code round(subtotal × percent / 100)}.
     */
    @DecimalMin(value = "0", message = "discountPercent không được âm")
    @DecimalMax(value = "100", message = "discountPercent tối đa 100")
    @Digits(integer = 3, fraction = MAX_DECIMALS, message = "discountPercent không hợp lệ")
    private BigDecimal discountPercent;

    /** The invoice-level discount as an amount (≥ 0, at most the subtotal — 1632). Ignored when {@link #discountPercent} is set. */
    @DecimalMin(value = "0", message = "discountAmount không được âm")
    @DecimalMax(value = MAX_MONEY, message = "discountAmount quá lớn")
    @Digits(integer = 13, fraction = MAX_DECIMALS, message = "discountAmount không hợp lệ")
    private BigDecimal discountAmount;

    /** Tax on the discounted subtotal, in percent (0-100); null/0 = no tax line. */
    @DecimalMin(value = "0", message = "taxPercent không được âm")
    @DecimalMax(value = "100", message = "taxPercent tối đa 100")
    @Digits(integer = 3, fraction = MAX_DECIMALS, message = "taxPercent không hợp lệ")
    private BigDecimal taxPercent;

    /**
     * The currency printed before every figure (a symbol or an ISO code, one line); blank = the billing profile's. It also
     * sets the rounding: 0 decimals for the dong ({@code VND}, {@code ₫}), 2 for everything else.
     */
    @Size(max = 8)
    private String currency;

    /** The BILL TO block; null/blank name = the client's name at issue. */
    @Valid
    private Party billTo;

    /** The issuer block at the top of the sheet; null/blank name = the agency's name at issue. */
    @Valid
    private Party issuer;

    /** One line of the sheet. */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class LineItem {

        /** The task this line bills (one of the request's {@code taskIds}); null = a free line. */
        private String taskId;

        @NotBlank(message = "Mô tả dòng không được để trống")
        @Size(max = DESCRIPTION_TEXT)
        private String description;

        @NotNull(message = "quantity không được để trống")
        @Min(value = 1, message = "quantity tối thiểu 1")
        @Max(value = 100_000, message = "quantity tối đa 100000")
        private Integer quantity;

        @NotNull(message = "unitPrice không được để trống")
        @DecimalMin(value = "0", message = "unitPrice không được âm")
        @DecimalMax(value = MAX_MONEY, message = "unitPrice quá lớn")
        @Digits(integer = 13, fraction = MAX_DECIMALS, message = "unitPrice không hợp lệ")
        private BigDecimal unitPrice;

        /** A per-line discount in percent (0-100); null/0 = none. */
        @DecimalMin(value = "0", message = "discountPercent không được âm")
        @DecimalMax(value = "100", message = "discountPercent tối đa 100")
        @Digits(integer = 3, fraction = MAX_DECIMALS, message = "discountPercent không hợp lệ")
        private BigDecimal discountPercent;

        /** The heading of the group this line is printed under (project / brand / free text); blank = none. */
        @Size(max = SHORT_TEXT)
        private String groupLabel;
    }

    /** A name / address / email block of the sheet (BILL TO, or the issuer). */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Party {

        @Size(max = SHORT_TEXT)
        private String name;

        @Size(max = LONG_TEXT)
        private String address;

        @Size(max = 254)
        private String email;
    }
}
