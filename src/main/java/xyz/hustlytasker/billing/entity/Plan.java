package xyz.hustlytasker.billing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * F17 §2.1 — danh mục gói + trần quota. <b>Đúng 3 hàng</b> ({@link PlanCode}), seed trong
 * {@code V17__billing_subscription.sql} từ {@code agency_manager/src/lib/billing/plans.ts} (bảng giá chủ sản
 * phẩm duyệt 2026-08-03, đối chiếu lại ở F17 §2.5 ngày 2026-09-09). Đây là bảng, không phải hằng số Java, để
 * đổi giá/trần là một {@code UPDATE} có audit chứ không phải một lần deploy — nhưng <b>không có endpoint ghi</b>
 * nào trong F17: đổi giá đi qua migration, đúng như đổi giá là một quyết định thương mại có ngày hiệu lực.
 *
 * <p><b>{@code null} = không giới hạn</b> cho mọi cột trần ({@code invoicesPerMonth}, {@code portalClients},
 * {@code fairUseMinutesPerMonth}). KHÔNG dùng 0, -1 hay {@code Integer.MAX_VALUE} — legacy ghi rõ mỗi cách
 * đó từng bị đọc nhầm thành "bằng không" ở đâu đó.
 *
 * <p><b>Dung lượng là byte THẬP PHÂN</b> (GB = 10⁹, không phải GiB = 2³⁰) vì Cloudflare R2 tính tiền theo GB
 * thập phân; quota phải cùng đơn vị với hoá đơn, nếu không "đã dùng hết 250 GB" trong app và "250 GB" trên
 * hoá đơn lệch nhau ~7%, luôn nghiêng về phía ta thu hụt.
 *
 * <p>{@code trialStorageBytes} là trần RIÊNG khi {@link SubscriptionStatus#TRIALING} (D3.2 — hàng phòng thủ duy
 * nhất của kỳ dùng thử không thẻ). Quota gate đọc theo {@code (plan, status)}, không chỉ theo {@code plan}.
 *
 * <p>{@code features} là mảng tên {@code PlanFeature} của legacy (13 giá trị) lưu {@code jsonb}; gate theo tính
 * năng ở Giai đoạn E chỉ áp cho tính năng ĐANG CÓ trên cây Spring (§2.3), phần còn lại ở {@code OPEN_ITEMS} §1B.
 */
@Entity
@Table(name = "\"Plan\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Plan extends BaseEntity {

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "code", updatable = false, nullable = false, columnDefinition = "text")
    private PlanCode code;

    @Column(name = "label", nullable = false, columnDefinition = "text")
    private String label;

    /** Giá mỗi tháng khi TRẢ THÁNG, VNĐ. Paddle bill VND (A2 → D1). */
    @Column(name = "\"monthlyVnd\"", nullable = false)
    private BigDecimal monthlyVnd;

    /** Giá mỗi tháng khi TRẢ NĂM (thu một lần = ×12), VNĐ. */
    @Column(name = "\"annualMonthlyVnd\"", nullable = false)
    private BigDecimal annualMonthlyVnd;

    /** Giá USD niêm yết — để đối chiếu landing tiếng Anh, KHÔNG dùng để tính tiền. */
    @Column(name = "\"monthlyUsd\"", nullable = false)
    private BigDecimal monthlyUsd;

    @Column(name = "\"annualMonthlyUsd\"", nullable = false)
    private BigDecimal annualMonthlyUsd;

    /** Ghế bao gồm trong giá. Ghế = {@code User} duy nhất trên mọi profile trong pool, trừ role CLIENT. */
    @Column(name = "\"seatsIncluded\"", nullable = false)
    private Integer seatsIncluded;

    /** Trần cứng — mua thêm ghế cũng không vượt được. */
    @Column(name = "\"seatCap\"", nullable = false)
    private Integer seatCap;

    /**
     * Đơn giá mỗi ghế mua thêm, VNĐ/tháng (BG10 đóng 2026-09-09). Trả năm = ×12.
     * <p><b>Không còn đường nào ra tới khách kể từ 2026-09-10</b> — chủ dự án chốt bảng giá tính bằng USD,
     * {@code PlanResponse} chỉ trả USD. Cột giữ lại vì lùi được, xem {@code V19}. Dùng {@link #extraSeatUsd}.
     */
    @Column(name = "\"extraSeatVnd\"", nullable = false)
    private BigDecimal extraSeatVnd;

    /**
     * Đơn giá mỗi ghế mua thêm, USD/tháng — <b>nguồn số cho 6 price ghế trong catalog Paddle</b> (Q10:
     * giá ghế đi theo gói, Studio $6 / Agency $5 / Scale $4). Trả năm = ×12. Thêm ở {@code V19}.
     */
    @Column(name = "\"extraSeatUsd\"", nullable = false)
    private BigDecimal extraSeatUsd;

    /**
     * <h2>Id giá Paddle — nguồn sự thật của SỐ TIỀN nằm ở Paddle, không nằm ở bảng này</h2>
     *
     * <p>Chốt 2026-09-10: admin <b>không gõ số tiền</b>, chỉ trỏ gói sang một price id; số tiền được
     * {@code syncPrices} đọc về từ Paddle lúc lưu id, và cập nhật tiếp qua webhook {@code price.updated}.
     * Nên bốn cột dưới đây là thứ admin đổi được lúc chạy, còn {@code monthlyUsd}/{@code annualMonthlyUsd}/
     * {@code extraSeatUsd} là <b>bản sao</b> — ai ghi tay vào chúng là đang dựng nguồn sự thật thứ hai.
     *
     * <p>{@code null} = gói chưa nối với catalog ⇒ checkout gói đó ném {@code BILLING_PLAN_NOT_CONFIGURED}
     * chứ không đi ra Paddle với một id rỗng. Trước 2026-09-10 bốn giá trị này nằm trong 12 biến môi trường
     * {@code PADDLE_PRICE_*} — đổi giá phải deploy lại; xem {@code V20}.
     */
    @Column(name = "\"paddlePriceIdMonth\"", columnDefinition = "text")
    private String paddlePriceIdMonth;

    @Column(name = "\"paddlePriceIdYear\"", columnDefinition = "text")
    private String paddlePriceIdYear;

    /** Ghế phụ là DÒNG GIÁ RIÊNG và có giá theo gói (Q10) — xem {@link #paddlePriceIdMonth}. */
    @Column(name = "\"paddleSeatPriceIdMonth\"", columnDefinition = "text")
    private String paddleSeatPriceIdMonth;

    @Column(name = "\"paddleSeatPriceIdYear\"", columnDefinition = "text")
    private String paddleSeatPriceIdYear;

    /** {@code null} = chưa từng đồng bộ ⇒ số tiền trong bảng mới là seed, chưa phải giá Paddle đang bán. */
    @Column(name = "\"priceSyncedAt\"")
    private LocalDateTime priceSyncedAt;

    @Column(name = "\"storageBytes\"", nullable = false)
    private Long storageBytes;

    @Column(name = "\"trialStorageBytes\"", nullable = false)
    private Long trialStorageBytes;

    @Column(name = "\"trialDays\"", nullable = false)
    private Integer trialDays;

    /** {@code BASIC} / {@code HD_1080P} / {@code UHD_4K}. F17 KHÔNG gate hàng này (BG3) — lưu để bảng giá đọc. */
    @Column(name = "\"videoQuality\"", nullable = false, columnDefinition = "text")
    private String videoQuality;

    /** Điều khoản mềm trong ToS, cố ý KHÔNG đo (§2.5 D4a). {@code null} = không giới hạn. */
    @Column(name = "\"fairUseMinutesPerMonth\"")
    private Integer fairUseMinutesPerMonth;

    /** Hàng tiêu thụ DUY NHẤT: đếm {@code Invoice} theo {@code issueDate} trong tháng dương lịch. */
    @Column(name = "\"invoicesPerMonth\"")
    private Integer invoicesPerMonth;

    @Column(name = "\"portalClients\"")
    private Integer portalClients;

    /** Số {@code Profile} chung một gói (Q-A2-3): 1 / 3 / 5. */
    @Column(name = "\"profilesIncluded\"", nullable = false)
    private Integer profilesIncluded;

    /** Không gate trong F17 (BG4/N18) — lưu để bảng giá đọc. */
    @Column(name = "\"retentionDays\"", nullable = false)
    private Integer retentionDays;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "features", nullable = false, columnDefinition = "jsonb")
    private List<String> features;

    @Column(name = "\"sortOrder\"", nullable = false)
    private Integer sortOrder;

    public boolean hasFeature(String feature) {
        return features != null && features.contains(feature);
    }
}
