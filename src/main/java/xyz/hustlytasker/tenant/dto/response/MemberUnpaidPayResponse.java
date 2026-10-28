package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.service.MemberUnpaidPayQuery;

import java.math.BigDecimal;
import java.util.List;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §5, H2) — the warning shown before (GET .../members/{userId}/unpaid-pay) and after
 * (DELETE .../members/{userId}) removing a member who still has pay coming: their Completed work not yet paid, period by period.
 * Removing them is never blocked by it — the editor is paid from the period snapshot, member or not.
 */
@Data
@Builder
public class MemberUnpaidPayResponse {

    private String userId;
    /** true when there is anything below — the web shows the warning only then. */
    private boolean hasUnpaidPay;
    /** Completed tasks not yet paid, all periods together. */
    private long taskCount;
    /**
     * Their pay in VND (task wages + adjustments), all periods together. Round D: null (and every {@code periods[].amountVnd}
     * null) when the caller may not read payroll money (not Profile ADMIN) — the counts stay.
     */
    private BigDecimal amountVnd;
    /** Newest period first; the tasks without a period last (periodId/periodName null, status "NONE"). */
    private List<Period> periods;

    @Data
    @Builder
    public static class Period {
        private String periodId;
        private String periodName;
        /** OPEN, LOCKED, CLOSED, or NONE for the tasks without a period. */
        private String status;
        private long taskCount;
        private BigDecimal amountVnd;
    }

    /** Round D: the same warning without any amount (for a workspace ADMIN who may not read payroll money). */
    public MemberUnpaidPayResponse withoutAmounts() {
        return MemberUnpaidPayResponse.builder()
                .userId(userId)
                .hasUnpaidPay(hasUnpaidPay)
                .taskCount(taskCount)
                .amountVnd(null)
                .periods(periods == null ? List.of() : periods.stream()
                        .map(line -> Period.builder()
                                .periodId(line.getPeriodId())
                                .periodName(line.getPeriodName())
                                .status(line.getStatus())
                                .taskCount(line.getTaskCount())
                                .amountVnd(null)
                                .build())
                        .toList())
                .build();
    }

    public static MemberUnpaidPayResponse of(String userId, MemberUnpaidPayQuery.UnpaidPay pay) {
        MemberUnpaidPayQuery.UnpaidPay p = pay == null ? MemberUnpaidPayQuery.UnpaidPay.none() : pay;
        return MemberUnpaidPayResponse.builder()
                .userId(userId)
                .hasUnpaidPay(p.any())
                .taskCount(p.taskCount())
                .amountVnd(p.amountVnd())
                .periods(p.periods().stream()
                        .map(line -> Period.builder()
                                .periodId(line.periodId())
                                .periodName(line.periodName())
                                .status(line.status())
                                .taskCount(line.taskCount())
                                .amountVnd(line.amountVnd())
                                .build())
                        .toList())
                .build();
    }
}
