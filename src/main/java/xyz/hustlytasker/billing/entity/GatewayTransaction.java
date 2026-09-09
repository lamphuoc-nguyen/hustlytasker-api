package xyz.hustlytasker.billing.entity;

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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F17 §2.1 — MỘT lần tiền vào/ra ở cổng, sổ cái ghi TRƯỚC khi khớp với thuê bao (khuôn legacy
 * {@code SubscriptionPayment}: "orderId rỗng = chưa khớp được đơn nào → màn chờ đối chiếu tay"). Hai FK về
 * {@code PlanSubscription}/{@code Profile} đều {@code ON DELETE SET NULL} — sổ tiền phải sống sót khi chủ của nó
 * biến mất, cùng lý do V12 đổi {@code AuditLog.workspaceId} sang SET NULL.
 *
 * <p>D7: {@code amount} là {@code BigDecimal} đơn vị tiền tệ thật (45.00 USD, 990000 VND), {@code currency}
 * tường minh; việc quy đổi sang/từ đơn vị nhỏ nhất của Paddle nằm TRONG {@code PaddlePaymentGateway}, không rò
 * ra đây. D11: không có dữ liệu thẻ. {@code rawPayload} giữ nguyên văn payload cổng để đối soát tay.
 *
 * <p>UNIQUE {@code (provider, providerTransactionId)} là lớp chống ghi trùng — cổng retry webhook là chuyện
 * chắc chắn, không phải hiếm.
 */
@Entity
@Table(name = "\"GatewayTransaction\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GatewayTransaction implements ProfileScopedEntity {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_REFUNDED = "REFUNDED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    /** {@code WebhookEvent.PROVIDER_PADDLE} (hoặc {@code fake} khi mock). */
    @Column(name = "provider", nullable = false, updatable = false, columnDefinition = "text")
    private String provider;

    @Column(name = "\"providerTransactionId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String providerTransactionId;

    @Column(name = "\"subscriptionId\"", columnDefinition = "text")
    private String subscriptionId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, columnDefinition = "text")
    private String currency;

    /** Một trong các hằng {@code STATUS_*}; CHECK constraint ở V17. */
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private String status;

    @Column(name = "\"occurredAt\"", nullable = false)
    private LocalDateTime occurredAt;

    @Column(name = "\"matchedAt\"")
    private LocalDateTime matchedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"rawPayload\"", nullable = false, columnDefinition = "jsonb")
    private String rawPayload;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
