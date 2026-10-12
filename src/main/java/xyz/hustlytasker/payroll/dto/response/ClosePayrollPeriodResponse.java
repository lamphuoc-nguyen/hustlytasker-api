package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code POST /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/close} (plan §2.1, §4.5): the period (now CLOSED,
 * for good), the tasks relabelled to {@code moveUnfinishedTo}, and — a warning only (plan §10.2) — the editors of the
 * snapshot who have no PAID payroll row yet; Record payment stays possible after Close.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClosePayrollPeriodResponse {

    private PayrollPeriodResponse period;
    private Integer movedTaskCount;
    /** The OPEN period the unfinished tasks went to; null when nothing was moved. */
    private String movedToPeriodId;
    /** Cancelled tasks of the period that left it (no period now; a restored one shows in "Tasks without a period"). */
    private Integer detachedTaskCount;
    private List<UnpaidEditor> unpaidEditors;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class UnpaidEditor {
        private String userId;
        private String username;
        private String nickname;
        /** TASK + ADJUSTMENT items of the editor, in dong. */
        private BigDecimal payVnd;
        private BigDecimal bonusVnd;
        private BigDecimal totalVnd;
    }
}
