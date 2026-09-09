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

import java.time.LocalDateTime;

/**
 * Q-A2-2 (2026-09-09) — gift/trial code do ADMIN hệ thống phát tay (khuôn legacy {@code RedemptionCode}, D2
 * 2026-08-03): mỗi code = gói X trong Y ngày. KHÔNG có code giảm % — giá đơn nhờ vậy bất biến. Sống song song
 * với trial tự phát 14 ngày (D3.1): code dùng cho trial dài hơn, cho ENTERPRISE, và cho chiến dịch ({@code maxUses}
 * > 1). Không phải {@code ProfileScopedEntity}: code không thuộc profile nào cho tới khi được nhập.
 *
 * <p>{@code code}: A–Z + 2–9, bỏ 0/O/1/I/L (gõ tay). {@code revokedAt}: code chưa nhập vô hiệu, lượt ĐÃ nhập
 * không bị rút lại. {@code redeemExpiresAt}: hạn chót ĐƯỢC NHẬP, khác hạn dùng gói. {@code note} bắt buộc — phát
 * cho ai / chiến dịch nào, 6 tháng sau còn biết.
 *
 * <p>Tên bảng có tiền tố {@code Plan} vì DB Neon production có thể đã mang bảng {@code RedemptionCode} của bản
 * Next.js (nhánh {@code claude/billing-2026-07}, push chưa xác nhận) — V17 KHÔNG được va tên với nó lúc G2.
 */
@Entity
@Table(name = "\"PlanRedemptionCode\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanRedemptionCode {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "code", nullable = false, updatable = false, columnDefinition = "text")
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"planCode\"", nullable = false, updatable = false, columnDefinition = "text")
    private PlanCode planCode;

    @Column(name = "\"durationDays\"", nullable = false, updatable = false)
    private Integer durationDays;

    @Builder.Default
    @Column(name = "\"maxUses\"", nullable = false)
    private Integer maxUses = 1;

    @Builder.Default
    @Column(name = "\"usedCount\"", nullable = false)
    private Integer usedCount = 0;

    @Column(name = "\"redeemExpiresAt\"")
    private LocalDateTime redeemExpiresAt;

    @Column(name = "note", nullable = false, columnDefinition = "text")
    private String note;

    @Column(name = "\"revokedAt\"")
    private LocalDateTime revokedAt;

    @Column(name = "\"createdById\"", nullable = false, updatable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
