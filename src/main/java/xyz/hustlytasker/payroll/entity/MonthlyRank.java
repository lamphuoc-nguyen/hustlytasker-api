package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;

/**
 * F13 · Payroll — bản đồ đầy đủ 14 cột ({@code V1__baseline.sql:907}). Dời từ
 * {@code task.rank.entity.MonthlyRank} (stopgap A7 của F04, chỉ map 6/14 cột, TODO(F13) "di dời sang
 * module payroll") — đóng OPEN_ITEMS N7. {@code task} giờ chỉ giữ port
 * {@code task.rank.MonthlyRankQuery}, không còn entity/repository nào.
 *
 * <p><b>{@code rank} là chữ cái</b> ({@code S/A/B/C/D/UNRANKED}, DB default {@code 'UNRANKED'}) —
 * KHÁC {@code MonthlyBonus.rank}, một {@code integer} (vị trí top-N), hai cột trùng tên nhưng khác
 * kiểu và khác nghĩa hoàn toàn. Xem {@code F13_PAYROLL_CHECKLIST.md} §0 review-pass Giai đoạn B.
 *
 * <p><b>D8 (shadow mode):</b> Giai đoạn C tính {@code totalTasks}/{@code totalPenalty}/{@code errorRate}
 * thật nhưng ghi {@code rank = "UNRANKED"} trên mọi dòng cho tới khi ngưỡng letter được chốt bằng một
 * bảng viết ra, không phải số ma thuật trong service.
 *
 * <p><b>{@code payrollLockId} luôn NULL lúc {@code createMany} (msg#25)</b> — FK thật trỏ tới
 * {@code PayrollLock(id)} ({@code ON DELETE SET NULL}), nhưng {@code PayrollLock} của cùng cycle chưa
 * tồn tại tại thời điểm đó (D10). Một {@code UPDATE} backfill riêng chạy SAU khi {@code PayrollLock}
 * được {@code upsert} (bước cuối transaction) mới gán giá trị này — xem
 * {@code PayrollRepository}/{@code MonthlyRankRepository} javadoc backfill method.
 */
@Entity
@Table(name = "\"MonthlyRank\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MonthlyRank extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    /**
     * Payroll period round A (V81) — unique (payrollPeriodId, userId): this row is the editor's summary taken at the period's
     * Lock. {@code MonthlyRankQuery.latestRankFor} reads the row of the workspace's newest LOCKED/CLOSED period.
     */
    @Column(name = "\"payrollPeriodId\"", columnDefinition = "text")
    private String payrollPeriodId;

    /** Legacy cycle month (V81: null on rows of app-made periods). */
    @Column(name = "month")
    private Integer month;

    /** Legacy cycle year (V81: null on rows of app-made periods). */
    @Column(name = "year")
    private Integer year;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    /** V81 — the editor's completed pay in the snapshot (sum of TASK items), in dong. V82 filled legacy LOCKED periods. */
    @Column(name = "\"baseVnd\"", precision = 65, scale = 30)
    private BigDecimal baseVnd;

    /** V81 — the member's payout currency at Lock (a {@code common.fx.BillingCurrency} code). */
    @Column(name = "\"payoutCurrency\"", columnDefinition = "text")
    private String payoutCurrency;

    @Builder.Default
    @Column(name = "\"totalTasks\"", nullable = false)
    private Integer totalTasks = 0;

    @Builder.Default
    @Column(name = "\"totalPenalty\"", nullable = false)
    private Integer totalPenalty = 0;

    @Builder.Default
    @Column(name = "\"errorRate\"", nullable = false)
    private Double errorRate = 0d;

    @Builder.Default
    @Column(name = "rank", nullable = false, columnDefinition = "text")
    private String rank = "UNRANKED";

    @Builder.Default
    @Column(name = "\"isLocked\"", nullable = false)
    private Boolean isLocked = false;

    // D10: NULL lúc create (msg#25), backfill bằng UPDATE riêng SAU khi PayrollLock tồn tại.
    @Column(name = "\"payrollLockId\"", columnDefinition = "text")
    private String payrollLockId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;
}
