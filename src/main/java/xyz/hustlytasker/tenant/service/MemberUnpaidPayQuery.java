package xyz.hustlytasker.tenant.service;

import java.math.BigDecimal;
import java.util.List;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §5, hole H2) — "does this member still have pay coming in this workspace?", asked
 * by Remove member before a person leaves a workspace. A port declared here and implemented by {@code payroll}
 * ({@code payroll.tenant.MemberUnpaidPayQueryAdapter}), the owner of the periods and payroll rows: {@code payroll -> tenant}
 * exists, so {@code tenant} may not depend on {@code payroll} (it would close a cycle — ModulithTest). Same pattern as
 * {@code tenant.quota.ProfileQuotaPort}; in {@code tenant::service}, which payroll already depends on.
 *
 * <p>Removing the member still works: the editor is paid from the period snapshot whether or not they are still a member
 * (plan §4.5). The answer is a WARNING for the person removing them.
 */
public interface MemberUnpaidPayQuery {

    /**
     * What {@code userId} has not been paid yet in {@code workspaceId}: their Completed tasks in OPEN periods (live figures),
     * their snapshot items in LOCKED/CLOSED periods where they have no PAID payroll row, and their Completed tasks without a
     * period. Empty ({@link UnpaidPay#none()}) when nothing.
     */
    UnpaidPay unpaidPayOf(String workspaceId, String userId);

    /** The total and its periods, newest first. {@code amountVnd} is the editor's pay in VND (task wages + adjustments). */
    record UnpaidPay(long taskCount, BigDecimal amountVnd, List<PeriodLine> periods) {

        public static UnpaidPay none() {
            return new UnpaidPay(0, BigDecimal.ZERO, List.of());
        }

        public boolean any() {
            return !periods.isEmpty();
        }
    }

    /**
     * One period with pay outstanding. {@code periodId}/{@code periodName} are null for the tasks without a period;
     * {@code status} is OPEN, LOCKED, CLOSED or NONE (no period).
     */
    record PeriodLine(String periodId, String periodName, String status, long taskCount, BigDecimal amountVnd) {
    }
}
