package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.3, §4.2, §5; V82) — one row of a period's pay: the snapshot of a completed
 * task taken at Lock ({@link PayrollPeriodItemKind#TASK}), or an admin's adjustment ({@link PayrollPeriodItemKind#ADJUSTMENT}).
 * Once a period is LOCKED/CLOSED, its pay, its per-folder breakdown and a payment's computed base are read from these rows,
 * never from the live tasks.
 *
 * <p>Immutable rows: no {@code updatedAt}, so not a {@code BaseEntity} (same shape as {@code MonthlyBonus}). {@code createdAt}
 * is filled by the auditing listener.
 *
 * <p>DB guards (V82): a task has at most one TASK item, ever (partial unique on {@code taskId}); one ADJUSTMENT per
 * {@code sourceItemId}; an item another period's adjustment points at cannot be deleted (FK); {@code taskId} has no FK, a
 * deleted task stays in the paid history. {@link #workspaceId} is the period's workspace (not in the plan's column list —
 * added so these rows sit under {@code WorkspaceScopedRepositoryTest}).
 *
 * <p>Folder path: {@link #clientName} is the task's own client (a Brand, or a Project); {@link #brandName} the Brand above
 * it (itself for a Brand); {@link #projectName} the Project (null when the task hangs off a Brand directly);
 * {@link #projectFolderName} the Sub-folder. Names as they were at snapshot time.
 */
@Entity
@Table(name = "\"PayrollPeriodItem\"", schema = "public")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriodItem implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"payrollPeriodId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String payrollPeriodId;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, columnDefinition = "text")
    private PayrollPeriodItemKind kind;

    /** TASK: the task (required). ADJUSTMENT: null. No FK — see the class javadoc. */
    @Column(name = "\"taskId\"", updatable = false, columnDefinition = "text")
    private String taskId;

    /** Who is paid: the task's assignee at snapshot time (not required to still be a member — plan §5 H2). */
    @Column(name = "\"assigneeId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String assigneeId;

    /** The pay in dong: {@code Task.value} at snapshot time, or the adjustment amount (may be negative). */
    @Column(name = "\"valueVnd\"", nullable = false, updatable = false, precision = 65, scale = 30)
    private BigDecimal valueVnd;

    @Column(name = "\"editorCurrency\"", updatable = false, columnDefinition = "text")
    private String editorCurrency;

    @Column(name = "\"editorAmount\"", updatable = false, precision = 65, scale = 30)
    private BigDecimal editorAmount;

    @Column(name = "title", updatable = false, columnDefinition = "text")
    private String title;

    @Column(name = "\"clientId\"", updatable = false)
    private Integer clientId;

    @Column(name = "\"clientName\"", updatable = false, columnDefinition = "text")
    private String clientName;

    @Column(name = "\"brandName\"", updatable = false, columnDefinition = "text")
    private String brandName;

    @Column(name = "\"projectName\"", updatable = false, columnDefinition = "text")
    private String projectName;

    @Column(name = "\"projectFolderId\"", updatable = false, columnDefinition = "text")
    private String projectFolderId;

    @Column(name = "\"projectFolderName\"", updatable = false, columnDefinition = "text")
    private String projectFolderName;

    @Column(name = "\"completedAt\"", updatable = false)
    private LocalDateTime completedAt;

    /** True only for the snapshots V82 rebuilt from current task figures for legacy LOCKED periods. */
    @Builder.Default
    @Column(name = "reconstructed", nullable = false, updatable = false)
    private Boolean reconstructed = false;

    /** ADJUSTMENT: required, non-blank (DB CHECK). */
    @Column(name = "reason", updatable = false, columnDefinition = "text")
    private String reason;

    /** ADJUSTMENT only: the item of an earlier period this adjustment makes up for; at most one adjustment per source. */
    @Column(name = "\"sourceItemId\"", updatable = false, columnDefinition = "text")
    private String sourceItemId;

    @Column(name = "\"createdById\"", updatable = false, columnDefinition = "text")
    private String createdById;

    @CreatedDate
    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
