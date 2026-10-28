package xyz.hustlytasker.finance.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F09 · hoá đơn — mapped đọc-only lần đầu bởi {@code portal} (msg#9, #11, cụm 5 của F09), <b>dời sang
 * module {@code finance} ở F14 D1 (2026-08-30)</b>: {@code finance} là writer DUY NHẤT
 * ({@code createInvoiceRecord}/{@code voidInvoice}), {@code portal} vẫn đọc nhưng qua cổng
 * {@code xyz.hustlytasker.portal.invoice.InvoicePortalQuery} mà {@code finance} implement, không còn import
 * entity này trực tiếp. Đối chiếu {@code V1__baseline.sql:826}.
 *
 * <p><b>Thông tin ngân hàng là ẢNH CHỤP, không phải join sống</b> (quyết định A6 của F09). {@code billingSnapshot}
 * và {@code clientSnapshot} là {@code jsonb} đã đông cứng lúc phát hành, nên một hoá đơn cũ hiển thị số tài
 * khoản <i>tại thời điểm đó</i> chứ không phải hôm nay. Đó là chuẩn mực kế toán, không phải bug cần "sửa"
 * bằng cách join sang {@code BillingProfile}. F14's {@code createInvoiceRecord} (msg#22) là nơi DUY NHẤT
 * ghi hai cột này — chụp lại {@code BillingProfile}/{@code Client} tại đúng thời điểm phát hành.
 *
 * <p>{@code jsonb} map thành {@code String} thô + {@code @JdbcTypeCode(SqlTypes.JSON)} — đúng tiền lệ đã có
 * của {@code TaskRawFootage}, {@code ReviewActivity}, {@code Profile}, không phát minh kiểu mới.
 *
 * <p>⚠️ <b>{@code clientId} là {@code ON DELETE RESTRICT}</b> ({@code Invoice_clientId_fkey}) — một client
 * đã có bất kỳ hoá đơn nào thì <b>không bao giờ hard-delete được</b>. F14 checklist §5 rủi ro: mọi hoá đơn
 * mới F14 tạo càng khoá chặt thêm client đó vào trạng thái không thể hard-delete.
 *
 * <p>⚠️ <b>{@code workspaceId} là {@code ON DELETE SET NULL}</b> ({@code Invoice_workspaceId_fkey}) — hard-
 * delete một workspace KHÔNG chặn (khác {@code clientId}), mà âm thầm null hoá cột này, để lại một hàng
 * implement {@link WorkspaceScopedEntity} nhưng không còn khớp bất kỳ finder theo {@code workspaceId} nào.
 * Xem F14 checklist §5/Giai đoạn C — cần một quyết định riêng, không dùng lại pattern RESTRICT của F13.
 *
 * <p>{@code clientDepositDeducted} nullable — số tiền THỰC đã trừ từ {@code Client.depositBalance} sau khi
 * clamp (F14 D5), khác {@code depositDeducted} (luôn có giá trị, presumably số YÊU CẦU). {@code voidInvoice}
 * đọc cột này để hoàn tiền, phải xử lý {@code null} như 0 (D5).
 */
@Entity
@Table(name = "\"Invoice\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Invoice extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"invoiceNumber\"", nullable = false, columnDefinition = "text")
    private String invoiceNumber;

    /** FK {@code Client(id)} {@code ON DELETE RESTRICT} — xem javadoc class. */
    @Column(name = "\"clientId\"", nullable = false)
    private Integer clientId;

    @Column(name = "\"createdBy\"", nullable = false, columnDefinition = "text")
    private String createdBy;

    @Column(name = "\"issueDate\"", nullable = false)
    private LocalDateTime issueDate;

    @Column(name = "\"dueDate\"")
    private LocalDateTime dueDate;

    @Column(name = "\"subtotalAmount\"", nullable = false)
    private BigDecimal subtotalAmount;

    @Column(name = "\"depositDeducted\"", nullable = false)
    private BigDecimal depositDeducted;

    @Column(name = "\"taxPercent\"", nullable = false)
    private BigDecimal taxPercent;

    @Column(name = "\"taxAmount\"", nullable = false)
    private BigDecimal taxAmount;

    @Column(name = "\"totalDue\"", nullable = false)
    private BigDecimal totalDue;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "status", nullable = false, columnDefinition = "\"InvoiceStatus\"")
    private InvoiceStatus status = InvoiceStatus.DRAFT;

    /** Đường dẫn tới PDF đã render và lưu. Null ⇒ phải render lại. */
    @Column(name = "\"filePath\"", columnDefinition = "text")
    private String filePath;

    @Column(name = "\"fileCreatedAt\"")
    private LocalDateTime fileCreatedAt;

    /** jsonb NOT NULL — ảnh chụp thông tin thanh toán lúc phát hành. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"billingSnapshot\"", nullable = false, columnDefinition = "jsonb")
    private String billingSnapshot;

    /** jsonb nullable — ảnh chụp thông tin khách lúc phát hành. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"clientSnapshot\"", columnDefinition = "jsonb")
    private String clientSnapshot;

    @Column(name = "\"workspaceId\"", columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"clientUserId\"", columnDefinition = "text")
    private String clientUserId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Column(name = "\"clientDepositDeducted\"")
    private BigDecimal clientDepositDeducted;

    /**
     * V85 (payroll period round B, KE-HOACH-KY-LUONG §2.5/§4.6) — the {@code PayrollPeriod} this invoice bills; null = no
     * period. {@code createInvoiceRecord} writes it once, on INSERT: the period the admin picked (every task must be in
     * it, 1608), else the one period all the invoice's tasks share, else null. {@code updatable = false}: a later save of
     * the row (deposit, totals, void) never moves it. FK RESTRICT to {@code PayrollPeriod} (see V85).
     */
    @Column(name = "\"payrollPeriodId\"", columnDefinition = "text", updatable = false)
    private String payrollPeriodId;

    // ---- Invoice editor (V99, 2026-10-17) — what the admin edited on the sheet, frozen at issue. NULL on invoices issued
    // before V99: every reader (PDF, portal, admin list) renders a NULL exactly as it rendered the invoice until then.

    /** The heading of the sheet; null = "INVOICE". */
    @Column(name = "\"title\"", columnDefinition = "text")
    private String title;

    /** The label printed next to the due date; null = "DUE DATE". */
    @Column(name = "\"dueDateLabel\"", columnDefinition = "text")
    private String dueDateLabel;

    /** The client's PO / reference; null = no such line. */
    @Column(name = "\"poReference\"", columnDefinition = "text")
    private String poReference;

    @Column(name = "\"notes\"", columnDefinition = "text")
    private String notes;

    @Column(name = "\"terms\"", columnDefinition = "text")
    private String terms;

    /** An http(s) link printed with the payment information; null = none. */
    @Column(name = "\"paymentLink\"", columnDefinition = "text")
    private String paymentLink;

    /** The invoice-level discount as entered when it was a percentage; null = entered as an amount, or no discount. */
    @Column(name = "\"discountPercent\"")
    private BigDecimal discountPercent;

    /** The invoice-level discount actually applied (0 = none). {@code totalDue = subtotal − discount + tax − deposit}. */
    @Builder.Default
    @Column(name = "\"discountAmount\"", nullable = false)
    private BigDecimal discountAmount = BigDecimal.ZERO;

    /**
     * The {@code Idempotency-Key} header of the create that issued this invoice (trimmed); null when none was sent (every
     * invoice before V99, and old clients). {@code UNIQUE ("workspaceId", "idempotencyKey") WHERE NOT NULL} (V99).
     */
    @Column(name = "\"idempotencyKey\"", columnDefinition = "text", updatable = false)
    private String idempotencyKey;

    /** SHA-256 (hex) of that create's request body — "the same submission" for a retry with the same key; null without key. */
    @Column(name = "\"requestHash\"", columnDefinition = "text", updatable = false)
    private String requestHash;
}
