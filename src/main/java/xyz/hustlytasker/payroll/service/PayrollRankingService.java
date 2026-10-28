package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.response.PayrollPeriodRankingResponse;

/** Round E (owner decision 2026-10-14) — the "Monthly rank" of a payroll period, shown in the web's analytics area. */
public interface PayrollRankingService {

    /**
     * The period's ranking: its {@code MonthlyRank} rows (written at Lock) with the period's bonuses as given at Lock. Round
     * E2 (owner answers of 2026-10-14): every period ranked by money — the editor's task pay, plus their adjustments of the
     * period when the workspace's "Count adjustments in the Monthly rank" switch is on (off by default) — ties: more tasks,
     * then the bonus calculation's userId order. Pay figures, so the Salary page's read rule — Profile ADMIN (failures
     * normalised to 1103), workspace active (1109), {@code PAYROLL_FULL}; 1603 for an unknown or foreign period. OPEN
     * period: no rows, {@code rankingAvailable = false}, whatever the switch.
     */
    PayrollPeriodRankingResponse getRanking(String callerUserId, String workspaceId, String periodId);
}
