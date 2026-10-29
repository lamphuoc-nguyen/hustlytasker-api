package xyz.hustlytasker.billing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * E2E_BILLING_FIX C2 ({@code V103}, OPEN_ITEMS N71) — một id thuê bao Paddle đã bị GỠ khỏi {@link PlanSubscription} khi khách
 * huỷ hẳn rồi mua lại. Sự kiện mang id nằm trong bảng này là sự kiện trễ của thuê bao cũ ⇒ không bao giờ được gắn lại
 * ({@code SubscriptionLifecycleServiceImpl.resolve}). Chỉ ghi, không sửa.
 */
@Entity
@Table(name = "\"PlanSubscriptionGatewayHistory\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanSubscriptionGatewayHistory {

    /** Giá trị duy nhất của {@link #reason} hiện có: checkout lại trên thuê bao CANCELED/EXPIRED. */
    public static final String REASON_RESUBSCRIBE = "resubscribe";

    @Id
    @Column(name = "\"paddleSubscriptionId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String paddleSubscriptionId;

    @Column(name = "\"subscriptionId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String subscriptionId;

    @Column(name = "\"detachedAt\"", updatable = false, nullable = false)
    private LocalDateTime detachedAt;

    @Column(name = "reason", updatable = false, nullable = false, columnDefinition = "text")
    private String reason;
}
