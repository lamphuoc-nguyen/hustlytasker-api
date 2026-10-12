package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;

import java.util.List;
import java.util.Optional;

@Repository
public interface MonthlyBonusRepository extends JpaRepository<MonthlyBonus, String> {

    // Cluster 1 (msg#5/#6) + msg#29 (trả response sau khi tính) — mọi bonus của một cycle.
    List<MonthlyBonus> findByWorkspaceIdAndMonthAndYear(String workspaceId, Integer month, Integer year);

    // confirmPayment — bonus đã tính của MỘT editor trong cycle; bonus client gửi lên phải khớp đúng số này.
    Optional<MonthlyBonus> findByUserIdAndWorkspaceIdAndMonthAndYear(String userId, String workspaceId,
                                                                     Integer month, Integer year);

    // WorkspaceHardDeletedEvent (F02 debt) — TOÀN BỘ cycle, cùng lý do PayrollRepository.deleteByWorkspaceId.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);

    // ---- Payroll period round A (V81): unique (payrollPeriodId, userId). ----

    /** Every bonus of a period (Lock response, Salary page). */
    List<MonthlyBonus> findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(String workspaceId, String payrollPeriodId);

    /** One editor's bonus in a period — a payment's bonus is exactly this (0 when absent). */
    Optional<MonthlyBonus> findByPayrollPeriodIdAndUserId(String payrollPeriodId, String userId);

    /** Unlock / re-Lock: drop the period's bonuses (bulk, runs at once). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM MonthlyBonus b WHERE b.workspaceId = :workspaceId AND b.payrollPeriodId = :payrollPeriodId")
    int deleteByWorkspaceIdAndPayrollPeriodId(@Param("workspaceId") String workspaceId,
                                              @Param("payrollPeriodId") String payrollPeriodId);

    /** Period list quick totals: the bonuses of each period of the workspace, summed (one GROUP BY). */
    @Query("SELECT b.payrollPeriodId AS payrollPeriodId, COALESCE(SUM(b.bonusAmount), 0) AS bonusTotal FROM MonthlyBonus b "
            + "WHERE b.workspaceId = :workspaceId AND b.payrollPeriodId IS NOT NULL GROUP BY b.payrollPeriodId")
    List<PeriodBonusTotal> sumBonusByPeriodForWorkspace(@Param("workspaceId") String workspaceId);

    interface PeriodBonusTotal {
        String getPayrollPeriodId();

        java.math.BigDecimal getBonusTotal();
    }
}
