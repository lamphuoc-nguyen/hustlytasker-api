package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One payroll period (payroll period round A, plan §2.1, §4.5): identity, status stamps and the quick totals of the period
 * list. Counts are for every member; money ({@link #payTotalVnd}, {@link #bonusTotalVnd}) only for workspace ADMIN/OWNER
 * (null for others — the B5 masking rule of task money).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriodResponse {

    private String id;
    private String workspaceId;
    private String name;
    /** OPEN, LOCKED or CLOSED. */
    private String status;
    private LocalDateTime openedAt;
    private String openedById;
    private LocalDateTime lockedAt;
    private String lockedById;
    private LocalDateTime closedAt;
    private String closedById;
    /** Set only on periods V80 made from an old workspace cycle. */
    private Integer legacyMonth;
    private Integer legacyYear;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** Tasks labelled with this period (archived included). */
    private Long taskCount;
    /** Of those, in Completed ("Hoàn tất"). */
    private Long completedTaskCount;
    /**
     * What Close must move to an open period (1605 without one): tasks not cancelled and not paid by the snapshot — not
     * Completed, or (LOCKED/CLOSED) Completed with an editor but not in the snapshot. Cancelled tasks are not counted (Close
     * detaches them); Completed tasks without an editor stay.
     */
    private Long unfinishedTaskCount;
    /**
     * Pay of the period in dong: OPEN = live value of its Completed tasks + its adjustments; LOCKED/CLOSED = the snapshot
     * (TASK + ADJUSTMENT items). Null for callers who are not workspace ADMIN.
     */
    private BigDecimal payTotalVnd;
    /** Sum of the top bonuses calculated at Lock (0 while OPEN). Null for callers who are not workspace ADMIN. */
    private BigDecimal bonusTotalVnd;

    public static PayrollPeriodResponse fromEntity(PayrollPeriod p) {
        return PayrollPeriodResponse.builder()
                .id(p.getId())
                .workspaceId(p.getWorkspaceId())
                .name(p.getName())
                .status(p.getStatus() != null ? p.getStatus().name() : null)
                .openedAt(p.getOpenedAt())
                .openedById(p.getOpenedById())
                .lockedAt(p.getLockedAt())
                .lockedById(p.getLockedById())
                .closedAt(p.getClosedAt())
                .closedById(p.getClosedById())
                .legacyMonth(p.getLegacyMonth())
                .legacyYear(p.getLegacyYear())
                .version(p.getVersion())
                .createdAt(p.getCreatedAt())
                .updatedAt(p.getUpdatedAt())
                .build();
    }
}
