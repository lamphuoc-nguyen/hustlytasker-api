package xyz.hustlytasker.task.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.math.BigDecimal;

/**
 * QA R3 VQ-05 (2026-10-09) — a task has ONE wage figure, in dong. It lives in two columns for history's sake: payroll counts
 * {@code Task.value} ({@code TaskRepository.sumValueByAssigneeIdForStatuses} and the payout-by-currency query), while profit
 * ({@link TaskProfitCalculator}), the task list's Pricing column and the agreed pay ({@code editorAmount} in VND, which the
 * generic update derives from {@code wageVND}) read {@code wageVND}. Editing only one of them used to make payroll pay one
 * amount while the task showed — and profit subtracted — another.
 *
 * <p>Every write path that takes the two fields (PATCH task, bulk update, create and batch create — MCP's update_task,
 * bulk_update and create_task go through those same services) resolves them here: one sent ⇒ it is the figure for both;
 * both sent ⇒ they must be the same amount ({@code compareTo}: 100 = 100.00), else {@code TASK_WAGE_MISMATCH} and nothing is
 * written; neither ⇒ {@code null} (the caller keeps what the task has). The pricing route ({@code updatePricing}) already
 * writes one converted figure to both.
 */
public final class TaskWageFigure {

    private TaskWageFigure() {
    }

    /** The one wage the request sets, or {@code null} when it sets none. */
    public static BigDecimal of(BigDecimal value, BigDecimal wageVND) {
        if (value != null && wageVND != null && value.compareTo(wageVND) != 0) {
            throw new AppException(ErrorCode.TASK_WAGE_MISMATCH);
        }
        return value != null ? value : wageVND;
    }

    /** {@link #of} without throwing: true when both are sent and differ. */
    public static boolean conflicts(BigDecimal value, BigDecimal wageVND) {
        return value != null && wageVND != null && value.compareTo(wageVND) != 0;
    }
}
