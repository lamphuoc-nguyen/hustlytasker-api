package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F13 · Payroll — trạng thái chi lương của một editor trong một cycle
 * ({@code V1__baseline.sql:1006}), unique {@code (userId, month, year, workspaceId)}.
 *
 * <p><b>Sự vắng mặt của dòng NÀY LÀ trạng thái {@code UNPAID}</b> — state diagram F13 §4:
 * {@code revertPayment} (msg#46) XOÁ THẬT dòng, không set {@code status = 'UNPAID'}. Đừng viết code
 * coi thiếu-dòng là lỗi.
 */
@Entity
@Table(name = "\"Payroll\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Payroll extends BaseEntity implements WorkspaceScopedEntity {

    public static final String STATUS_UNPAID = "UNPAID";
    public static final String STATUS_PAID = "PAID";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "month", nullable = false)
    private Integer month;

    @Column(name = "year", nullable = false)
    private Integer year;

    @Builder.Default
    @Column(name = "\"baseSalary\"", nullable = false, precision = 65, scale = 30)
    private BigDecimal baseSalary = BigDecimal.ZERO;

    @Builder.Default
    @Column(name = "bonus", nullable = false, precision = 65, scale = 30)
    private BigDecimal bonus = BigDecimal.ZERO;

    @Column(name = "\"totalAmount\"", nullable = false, precision = 65, scale = 30)
    private BigDecimal totalAmount;

    @Builder.Default
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private String status = STATUS_UNPAID;

    @Column(name = "\"paidAt\"")
    private LocalDateTime paidAt;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    // V65 — what was actually paid. baseSalary/bonus/totalAmount stay in dong (payroll's internal figure); these record
    // the member's payout currency, the amount in it, and the VND per unit of it when the payment was recorded.
    @Builder.Default
    @Column(name = "\"payoutCurrency\"", nullable = false, columnDefinition = "text")
    private String payoutCurrency = "VND";

    @Column(name = "\"payoutAmount\"", precision = 65, scale = 30)
    private BigDecimal payoutAmount;

    @Column(name = "\"payoutRate\"", precision = 65, scale = 30)
    private BigDecimal payoutRate;
}
