package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F13 · Payroll — một dòng thưởng top-N của một cycle ({@code V1__baseline.sql:887}), unique
 * {@code (userId, month, year, workspaceId)}.
 *
 * <p><b>⚠️ Sửa lại so với F13 checklist §1 "Answerable from code" (bản đầu ghi sai):</b> bảng này
 * KHÔNG có {@code createdAt}/{@code updatedAt} — chỉ có {@code calculatedAt timestamp DEFAULT
 * CURRENT_TIMESTAMP NOT NULL}. Entity vì vậy KHÔNG extend {@link xyz.hustlytasker.common.entity.BaseEntity}
 * (extend nó sẽ khiến Hibernate đòi cột {@code updatedAt} không tồn tại, vỡ ở {@code ddl-auto: validate}
 * chứ không phải lúc biên dịch). Phát hiện lúc đối chiếu DDL viết entity Giai đoạn B — đúng dạng lỗi mà
 * §0 review-pass Giai đoạn A đã tự nhận: một khẳng định "nghe có vẻ" đúng nhưng chưa đo.
 *
 * <p><b>{@code rank} là {@code integer NOT NULL}</b> — vị trí top-N (1/2/3), KHÁC hoàn toàn
 * {@link MonthlyRank#getRank()} (chữ cái {@code S/A/B/C/D/UNRANKED}). Hai cột trùng tên, khác kiểu,
 * khác nghĩa — không được nhầm khi viết {@code PayrollBonusService.calculate} ở Giai đoạn C.
 *
 * <p><b>D7 — {@code executionTimeHours}</b> ({@code double precision NOT NULL}, không default, diagram
 * không vẽ): ghi {@code 0} lúc {@code create} (msg#25) vì không message nào của F13 tái tạo được giá
 * trị này — legacy app tính nó bằng cách khác, ngoài phạm vi F13.
 */
@Entity
@Table(name = "\"MonthlyBonus\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MonthlyBonus implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    /** Payroll period round A (V81) — unique (payrollPeriodId, userId); null only on rows of pre-period code paths. */
    @Column(name = "\"payrollPeriodId\"", columnDefinition = "text")
    private String payrollPeriodId;

    /** Legacy cycle month (V81: null on rows of app-made periods). */
    @Column(name = "month")
    private Integer month;

    /** Legacy cycle year (V81: null on rows of app-made periods). */
    @Column(name = "year")
    private Integer year;

    // Vị trí top-N (1/2/3; round A: 1..10 from BonusTier) — KHÔNG PHẢI chữ cái, xem javadoc lớp.
    @Column(name = "rank", nullable = false)
    private Integer rank;

    @Column(name = "revenue", nullable = false, precision = 65, scale = 30)
    private BigDecimal revenue;

    // D7: ghi 0 khi F13 không tái tạo được giá trị thật.
    @Column(name = "\"executionTimeHours\"", nullable = false)
    private Double executionTimeHours;

    @Column(name = "\"bonusAmount\"", nullable = false, precision = 65, scale = 30)
    private BigDecimal bonusAmount;

    @Column(name = "\"calculatedAt\"", nullable = false)
    private LocalDateTime calculatedAt;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Column(name = "\"bonusPercent\"", precision = 65, scale = 30)
    private BigDecimal bonusPercent = BigDecimal.ZERO;
}
