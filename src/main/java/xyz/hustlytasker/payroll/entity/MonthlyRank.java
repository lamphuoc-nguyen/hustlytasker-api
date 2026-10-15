package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;

/**
 * F13 · Payroll ({@code V1__baseline.sql:907}). Dời từ {@code task.rank.entity.MonthlyRank} (stopgap A7 của F04) — đóng
 * OPEN_ITEMS N7.
 *
 * <p><b>Round A2 (owner Q3 + Q6, 2026-10-12): the per-editor PAY summary written at Lock</b> — {@code baseVnd},
 * {@code totalTasks}, {@code payoutCurrency}; the top-N bonus is computed at Lock from the same figures ({@code BonusTierRanking}).
 * Penalty points and the A/B/C/D grade are gone from the system; round E (owner decision 2026-10-13) dropped their columns
 * {@code "totalPenalty"}, {@code "errorRate"} and {@code rank} (V86).
 *
 * <p><b>{@code payrollLockId}</b> — the legacy cycle lock this row was taken under. The {@code PayrollLock} table and the
 * foreign key are gone (V86); the column stays with its legacy values and new rows leave it NULL.
 *
 * <p><b>Round E (owner decision 2026-10-14): kept, and shown.</b> The Lock writes one row per snapshot editor, Revert bonuses
 * and the workspace hard delete delete them, and {@code PayrollRankingServiceImpl} reads them for the "Monthly rank" view of
 * the web's analytics area ({@code GET …/payroll/periods/{periodId}/ranking}, with the period's {@code MonthlyBonus}). Legacy
 * rows (month/year of the old app, linked to their period by V81/V82) are shown too.
 *
 * <p><b>Round E2 (owner answers of 2026-10-14).</b> The view ranks every period — the old app's included — by money:
 * {@code baseVnd}, plus the editor's ADJUSTMENT items of the period when the workspace switch
 * {@code WorkspaceSettings.monthlyRankCountsAdjustments} is on (off by default); ties by {@code totalTasks}, then userId (the
 * bonus calculation's order). This row is never rewritten for that: the switch is applied when the ranking is read, and the
 * bonus given at Lock ({@code MonthlyBonus}) stays as it is.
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
     * Lock.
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
    @Column(name = "\"isLocked\"", nullable = false)
    private Boolean isLocked = false;

    // Legacy only (V86 dropped PayrollLock and this column's foreign key); NULL on every row written since round A.
    @Column(name = "\"payrollLockId\"", columnDefinition = "text")
    private String payrollLockId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;
}
