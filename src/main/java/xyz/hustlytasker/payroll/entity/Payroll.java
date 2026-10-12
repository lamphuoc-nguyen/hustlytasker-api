package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F13 · Payroll — một lần chi lương của một editor trong một kỳ lương ({@code V1__baseline.sql:1006}, V81).
 *
 * <p><b>Không có dòng PAID nào cho (kỳ, editor) LÀ trạng thái chưa trả</b> — đừng viết code coi thiếu-dòng là lỗi.
 *
 * <p><b>Payroll period round A (V81):</b> keyed by {@link #payrollPeriodId}, no longer by (userId, month, year,
 * workspaceId) — that unique key is gone. One PAID row per (period, user) (partial unique); a revert keeps the row as
 * {@link #STATUS_REVERTED} with {@link #revertedAt}/{@link #revertedById}/{@link #revertReason} (Q5=A) and a new payment
 * makes a new row. {@link #computedBase} is the server's base (Q1=B, null on legacy rows); a {@link #baseSalary} that
 * differs needs {@link #baseOverrideReason} (1607, DB CHECK). {@link #month}/{@link #year} are legacy (null on rows of
 * app-made periods). Written only by {@code PayrollPaymentServiceImpl} (Record payment / Revert payment). A legacy
 * {@link #STATUS_UNPAID} row is never a payment (Record payment upgrades it in place).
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
    /** V81 — a payment undone; the row stays (Q5=A). */
    public static final String STATUS_REVERTED = "REVERTED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    /** V81 — the period this row pays. Null only on rows written by pre-period code paths. */
    @Column(name = "\"payrollPeriodId\"", columnDefinition = "text")
    private String payrollPeriodId;

    /** Legacy cycle month (null on rows of app-made periods). */
    @Column(name = "month")
    private Integer month;

    /** Legacy cycle year (null on rows of app-made periods). */
    @Column(name = "year")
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

    /** V81 (Q1=B) — the base the server computed (sum of the editor's TASK + ADJUSTMENT items); null on legacy rows. */
    @Column(name = "\"computedBase\"", precision = 65, scale = 30)
    private BigDecimal computedBase;

    /** V81 — required (non-blank) whenever {@link #baseSalary} differs from a non-null {@link #computedBase}. */
    @Column(name = "\"baseOverrideReason\"", columnDefinition = "text")
    private String baseOverrideReason;

    /** V81 (Q5=A) — set together with {@link #STATUS_REVERTED} (DB CHECK: REVERTED needs revertedAt). */
    @Column(name = "\"revertedAt\"")
    private LocalDateTime revertedAt;

    @Column(name = "\"revertedById\"", columnDefinition = "text")
    private String revertedById;

    @Column(name = "\"revertReason\"", columnDefinition = "text")
    private String revertReason;
}
