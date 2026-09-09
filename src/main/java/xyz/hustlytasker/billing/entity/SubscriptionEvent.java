package xyz.hustlytasker.billing.entity;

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
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/**
 * F17 §2.1 — nhật ký CHUYỂN TRẠNG THÁI của một thuê bao, append-only. Hai người đọc: sweep đối soát D8 (so
 * "Paddle nói" với "ta nói") và màn lịch sử gói của OWNER. Khác {@code AuditLog} (portal): dòng audit là "ai
 * làm gì", dòng này là "trạng thái đi từ đâu tới đâu vì sao" — mỗi lần chuyển ghi CẢ hai.
 *
 * <p>{@code webhookEventId} trỏ về {@code WebhookEvent.id} (module {@code webhook}) khi nguồn là
 * {@link SubscriptionEventSource#WEBHOOK} — khoá thô, không FK, vì sổ webhook có vòng đời riêng (sweep, dead-letter).
 */
@Entity
@Table(name = "\"SubscriptionEvent\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubscriptionEvent implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"subscriptionId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String subscriptionId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    /** Tên sự kiện nghiệp vụ, vd {@code trial_started}, {@code payment_failed}, {@code plan_changed}, {@code override_granted}. */
    @Column(name = "type", nullable = false, updatable = false, columnDefinition = "text")
    private String type;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"fromStatus\"", updatable = false, columnDefinition = "text")
    private SubscriptionStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"toStatus\"", updatable = false, columnDefinition = "text")
    private SubscriptionStatus toStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, updatable = false, columnDefinition = "text")
    private SubscriptionEventSource source;

    @Column(name = "\"webhookEventId\"", updatable = false, columnDefinition = "text")
    private String webhookEventId;

    @Column(name = "note", updatable = false, columnDefinition = "text")
    private String note;

    @Column(name = "\"occurredAt\"", nullable = false, updatable = false)
    private LocalDateTime occurredAt;
}
