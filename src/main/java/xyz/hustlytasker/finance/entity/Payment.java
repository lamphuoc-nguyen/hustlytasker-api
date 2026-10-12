package xyz.hustlytasker.finance.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F14 · một lượt ghi nhận thanh toán của khách ({@code V1__baseline.sql:986}) — bảng hoàn toàn mới với
 * Java, chưa từng có entity/repository nào map trước F14.
 *
 * <p>⚠️ <b>Zero foreign key</b> — {@code clientId}, {@code invoiceId} đều là scalar KHÔNG FK trên baseline
 * DDL (đúng như class diagram tự vẽ nhãn "không FK", không phải một lỗ hổng lộ ra sau khi đối chiếu).
 * Mọi ràng buộc tham chiếu ({@code client.findFirst} trước insert, {@code invoice.findFirst} khi
 * {@code invoiceId} có giá trị) là kiểm ở tầng application, Postgres không backstop giúp — một bug trong
 * service tạo ra một hàng tiền mồ côi âm thầm, không phải một constraint violation ồn ào.
 *
 * <p>{@code invoiceId} nullable — F14 sequence msg#42 "recordPayment(clientId, amount, invoiceId?, ...)":
 * một payment không nhất thiết gắn với hoá đơn nào (khách trả tiền đặt cọc trước khi có invoice).
 */
@Entity
@Table(name = "\"Payment\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Payment extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"clientId\"", nullable = false)
    private Integer clientId;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    /** Scalar KHÔNG FK — xem javadoc class. Nullable: một payment không nhất thiết gắn hoá đơn. */
    @Column(name = "\"invoiceId\"", columnDefinition = "text")
    private String invoiceId;

    @Builder.Default
    @Column(name = "amount", nullable = false)
    private BigDecimal amount = BigDecimal.ZERO;

    @Column(name = "\"paidAt\"", nullable = false)
    private LocalDateTime paidAt;

    @Column(name = "method", columnDefinition = "text")
    private String method;

    @Column(name = "note", columnDefinition = "text")
    private String note;

    /** Ai bấm nút ghi nhận — {@code User.id}, khoá thô String, không {@code @ManyToOne}. */
    @Column(name = "\"recordedById\"", columnDefinition = "text")
    private String recordedById;

    /**
     * QA R3 VQ-03 (V79) — the operation key the client sent with this Record payment submission (header
     * {@code Idempotency-Key}), or null (old clients, rows before V79). {@code UNIQUE ("workspaceId", "idempotencyKey")}
     * where not null: one key names one payment in a workspace. Never changes after insert.
     */
    @Column(name = "\"idempotencyKey\"", columnDefinition = "text", updatable = false)
    private String idempotencyKey;
}
