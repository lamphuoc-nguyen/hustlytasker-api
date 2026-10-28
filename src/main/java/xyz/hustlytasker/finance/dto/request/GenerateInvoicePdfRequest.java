package xyz.hustlytasker.finance.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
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

    // Invoice editor (V99), final review 2026-10-19: the sheet-level editor fields (title, notes, terms, payment link, BILL TO,
    // discount, tax, ...) are NOT accepted here. A stored invoice prints its own frozen fields and ignores the payload
    // (QA R3 VQ-07); an unissued sheet is printed only by the editor's preview route (POST .../invoice-preview/pdf), which
    // validates and cleans every field like create and stamps the page PREVIEW. Taking them here would only add an
    // unbounded, unstamped way to print an invoice-looking page from arbitrary text.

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
        /** Invoice editor (V99) — per-line discount in percent; null = none. Bounded like the editor's own line. */
        @DecimalMin(value = "0")
        @DecimalMax(value = "100")
        @Digits(integer = 3, fraction = CreateInvoiceRequest.MAX_DECIMALS)
        private BigDecimal discountPercent;
        /** Invoice editor (V99) — the heading of the group the line prints under; null = none. */
        @Size(max = CreateInvoiceRequest.SHORT_TEXT)
        private String groupLabel;
    }
}
