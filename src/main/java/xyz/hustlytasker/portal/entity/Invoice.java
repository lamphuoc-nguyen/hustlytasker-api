package xyz.hustlytasker.portal.entity;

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
 * F09 · hoá đơn hiển thị và tải về trên portal (msg#9, #11, và cả cụm 5). Đối chiếu
 * {@code V1__baseline.sql:826}.
 *
 * <p><b>Thông tin ngân hàng là ẢNH CHỤP, không phải join sống</b> (quyết định A6). {@code billingSnapshot}
 * và {@code clientSnapshot} là {@code jsonb} đã đông cứng lúc phát hành, nên một hoá đơn cũ hiển thị số tài
 * khoản <i>tại thời điểm đó</i> chứ không phải hôm nay. Đó là chuẩn mực kế toán, không phải bug cần "sửa"
 * bằng cách join sang {@code BillingProfile}. msg#11 "invoices (bank whitelist)" là lọc trắng trên chính
 * JSON này.
 *
 * <p>{@code jsonb} map thành {@code String} thô + {@code @JdbcTypeCode(SqlTypes.JSON)} — đúng tiền lệ đã có
 * của {@code TaskRawFootage}, {@code ReviewActivity}, {@code Profile}, không phát minh kiểu mới.
 *
 * <p>⚠️ <b>{@code clientId} là {@code ON DELETE RESTRICT}</b> ({@code Invoice_clientId_fkey}) — một client
 * đã có bất kỳ hoá đơn nào thì <b>không bao giờ hard-delete được</b>. Điều đó thu hẹp A11 xuống chỉ còn cửa
 * sổ soft-delete: với nhóm khách này, "sống tới lúc hard-delete" đồng nghĩa "sống mãi", và đó chính là lý do
 * A11 chọn khai tử link ngay khi soft-delete.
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

    /** Đường dẫn tới PDF đã render và lưu. Null ⇒ cụm 5 phải render lại (msg#52). */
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
}
