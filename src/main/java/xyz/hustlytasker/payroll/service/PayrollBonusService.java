package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.response.PayrollPeriodLockResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodResponse;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.1, §4.5) — Lock ("Calculate bonuses") and Unlock ("Revert bonuses") of ONE
 * period. Replaces the workspace-cycle {@code calculate/revert/getLockStatus} (the period's state is
 * {@code PayrollPeriod.status}, listed by {@code PayrollPeriodService}).
 */
public interface PayrollBonusService {

    /**
     * OPEN -> LOCKED: snapshot every Completed task of the period into {@code PayrollPeriodItem}, one {@code MonthlyRank} per
     * editor, bonuses from the profile's {@code BonusTier}s. 1603 unknown/foreign period, 1197 already LOCKED/CLOSED, 1199 no
     * Completed task with an editor, 1357 a PAID payroll row already in the period, 1348 a task already snapshotted elsewhere.
     */
    PayrollPeriodLockResponse lock(String callerUserId, String workspaceId, String periodId);

    /**
     * LOCKED -> OPEN: delete the TASK snapshot, bonuses and ranks (adjustments stay). 1355 period not LOCKED (OPEN), 1197
     * CLOSED, 1357 a PAID payroll row in the period or an adjustment of another period made against its items.
     */
    PayrollPeriodResponse unlock(String callerUserId, String workspaceId, String periodId);
}
