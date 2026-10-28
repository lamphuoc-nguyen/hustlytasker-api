package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.entity.MonthlyRank;

import java.util.List;
import java.util.Optional;

@Repository
public interface MonthlyRankRepository extends JpaRepository<MonthlyRank, String> {

    // Legacy cycle read (pre-period rows carry month/year). Round A: no main code reads it any more (the Salary page reads by
    // period); kept while tests of the payment/query rewrite still use it — delete with them.
    List<MonthlyRank> findByWorkspaceIdAndMonthAndYear(String workspaceId, Integer month, Integer year);

    // Round A (ka-period): the cycle writes are gone with PayrollLock — Lock/Unlock delete and write ranks by period below;
    // MonthlyRank.payrollLockId stays NULL on new rows (D10 backfill retired, PayrollLockBackfillFlushIntegrationTest now
    // pins the same flush rule on casLock/casClose).

    // ---- Payroll period round A (V81): unique (payrollPeriodId, userId); the per-editor summary of a Lock. ----

    /** Every editor's summary of a period — round E: the "Monthly rank" view reads it ({@code PayrollRankingServiceImpl}). */
    List<MonthlyRank> findByWorkspaceIdAndPayrollPeriodId(String workspaceId, String payrollPeriodId);

    /** One editor's summary in a period (round A2: no main code reads it any more since the rank D guard is gone; tests do). */
    Optional<MonthlyRank> findByPayrollPeriodIdAndUserId(String payrollPeriodId, String userId);

    /** Unlock / re-Lock: drop the period's summaries (bulk, runs at once). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM MonthlyRank m WHERE m.workspaceId = :workspaceId AND m.payrollPeriodId = :payrollPeriodId")
    int deleteByWorkspaceIdAndPayrollPeriodId(@Param("workspaceId") String workspaceId,
                                              @Param("payrollPeriodId") String payrollPeriodId);

    /**
     * WorkspaceHardDeletedEvent — round A: "MonthlyRank" rows now reference a period (FK RESTRICT), so they must go before
     * the periods instead of cascading after the workspace.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM MonthlyRank m WHERE m.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") String workspaceId);
}
