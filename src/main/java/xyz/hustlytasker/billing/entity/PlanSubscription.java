package xyz.hustlytasker.billing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/**
 * F17 §2.1 — MỘT gói đang gắn vào MỘT profile sở hữu ({@code ownerProfileId}, unique) và phủ tối đa
 * {@code Plan.profilesIncluded} profile qua {@link PlanSubscriptionMember} (Q-A2-3, 2026-09-09: "tổ chức" 1/3/5 =
 * {@code Profile} chung pool, như legacy {@code Subscription.profiles[]}; workspace KHÔNG giới hạn).
 *
 * <p>Tên có tiền tố {@code Plan} vì {@code GuestSubscription} (F08) và {@code PushSubscription} (F12/H9) đã
 * chiếm chữ "Subscription" cho hai khái niệm không liên quan (F17 §0 "va tên").
 *
 * <p><b>Ba nhóm cột, ba vòng đời khác nhau:</b>
 * <ul>
 *   <li><b>Trạng thái thô</b> ({@code status}, {@code trialEndsAt}, {@code currentPeriod*}, {@code graceEndsAt},
 *       {@code canceledAt}) — ghi bởi webhook Paddle (§4, CAS qua {@code @Version}) hoặc hai ngoại lệ có chủ ý
 *       (nhập code, override). Quyền dùng thực tế là thứ DẪN XUẤT từ nhóm này + {@code now} ở tầng service.</li>
 *   <li><b>Định danh phía cổng</b> ({@code paddleCustomerId}, {@code paddleSubscriptionId}) — D11: KHÔNG BAO GIỜ
 *       có dữ liệu thẻ ở đây; chỉ id do cổng trả về. Null khi thuê bao chỉ sống bằng code/override.</li>
 *   <li><b>Override tay</b> (Q-A2-4, legacy D4) — trần THAY THẾ, không cộng thêm; {@code overrideUntil} rỗng =
 *       vĩnh viễn; {@code overrideNote} BẮT BUỘC khi cấp (một ngoại lệ không ghi lý do thì 6 tháng sau không ai
 *       dám gỡ). Chỉ ADMIN hệ thống ghi, có audit.</li>
 * </ul>
 *
 * <p>{@code getProfileId()} trả về profile SỞ HỮU — trục tenant của {@link ProfileScopedEntity} (D13).
 */
@Entity
@Table(name = "\"PlanSubscription\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanSubscription extends BaseEntity implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"ownerProfileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String ownerProfileId;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"planCode\"", nullable = false, columnDefinition = "text")
    private PlanCode planCode;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private SubscriptionStatus status = SubscriptionStatus.PENDING;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "\"billingInterval\"", nullable = false, columnDefinition = "text")
    private BillingInterval billingInterval = BillingInterval.MONTH;

    /** Ghế mua thêm ngoài {@code Plan.seatsIncluded}; trần hiệu lực = min(seatCap, included + purchased). */
    @Builder.Default
    @Column(name = "\"purchasedSeats\"", nullable = false)
    private Integer purchasedSeats = 0;

    @Column(name = "\"trialEndsAt\"")
    private LocalDateTime trialEndsAt;

    @Column(name = "\"currentPeriodStart\"")
    private LocalDateTime currentPeriodStart;

    @Column(name = "\"currentPeriodEnd\"")
    private LocalDateTime currentPeriodEnd;

    /** Hết GRACE (chỉ-đọc 30 ngày, D6) — null thì service dẫn xuất = mốc-hết-hiệu-lực-cuối + graceDays. */
    @Column(name = "\"graceEndsAt\"")
    private LocalDateTime graceEndsAt;

    @Column(name = "\"canceledAt\"")
    private LocalDateTime canceledAt;

    @Column(name = "\"paddleCustomerId\"", columnDefinition = "text")
    private String paddleCustomerId;

    @Column(name = "\"paddleSubscriptionId\"", columnDefinition = "text")
    private String paddleSubscriptionId;

    @Column(name = "\"overrideSeats\"")
    private Integer overrideSeats;

    @Column(name = "\"overrideStorageBytes\"")
    private Long overrideStorageBytes;

    @Column(name = "\"overrideUntil\"")
    private LocalDateTime overrideUntil;

    @Column(name = "\"overrideNote\"", columnDefinition = "text")
    private String overrideNote;

    /** CAS cho chuyển trạng thái từ webhook (§4) — cùng khuôn {@code Task.version} của F04. */
    @Version
    @Builder.Default
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Override
    public String getProfileId() {
        return ownerProfileId;
    }
}
