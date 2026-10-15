package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Payroll period round A (V82) — the snapshot rows of a period. Every multi-row read is scoped by {@code workspaceId}
 * (WorkspaceScopedRepositoryTest): callers pass the workspace of the period they already resolved with
 * {@code PayrollPeriodRepository.findByIdAndWorkspaceId}.
 */
@Repository
public interface PayrollPeriodItemRepository extends JpaRepository<PayrollPeriodItem, String> {

    /** Every row of a period (TASK and ADJUSTMENT), for the Salary breakdown and the discrepancies. */
    List<PayrollPeriodItem> findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(String workspaceId,
                                                                                                    String payrollPeriodId);

    /** The rows of one editor in a period (breakdown of one Salary row). */
    List<PayrollPeriodItem> findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(String workspaceId,
                                                                                                    String payrollPeriodId,
                                                                                                    String assigneeId);

    /** Rows of one kind in a period (e.g. the TASK items Unlock deletes, the ADJUSTMENTs it keeps). */
    List<PayrollPeriodItem> findByWorkspaceIdAndPayrollPeriodIdAndKind(String workspaceId, String payrollPeriodId,
                                                                       PayrollPeriodItemKind kind);

    /**
     * Per editor: the period's pay in dong (TASK + ADJUSTMENT) and the TASK item count — the payment's {@code computedBase}
     * (Q1=B) and the Lock's {@code MonthlyRank.baseVnd}/{@code totalTasks} come from here, one GROUP BY.
     */
    @Query("SELECT i.assigneeId AS assigneeId, "
            + "COALESCE(SUM(CASE WHEN i.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.TASK THEN i.valueVnd ELSE 0 END), 0) AS taskTotal, "
            + "COALESCE(SUM(CASE WHEN i.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.ADJUSTMENT THEN i.valueVnd ELSE 0 END), 0) AS adjustmentTotal, "
            + "SUM(CASE WHEN i.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.TASK THEN 1 ELSE 0 END) AS taskCount "
            + "FROM PayrollPeriodItem i WHERE i.workspaceId = :workspaceId AND i.payrollPeriodId = :payrollPeriodId "
            + "GROUP BY i.assigneeId")
    List<AssigneeItemTotals> sumByAssigneeForPeriod(@Param("workspaceId") String workspaceId,
                                                    @Param("payrollPeriodId") String payrollPeriodId);

    /** {@link #sumByAssigneeForPeriod} for one editor: TASK + ADJUSTMENT pay in dong (0 when none). */
    @Query("SELECT COALESCE(SUM(i.valueVnd), 0) FROM PayrollPeriodItem i "
            + "WHERE i.workspaceId = :workspaceId AND i.payrollPeriodId = :payrollPeriodId AND i.assigneeId = :assigneeId")
    BigDecimal sumValueVndForAssignee(@Param("workspaceId") String workspaceId,
                                      @Param("payrollPeriodId") String payrollPeriodId,
                                      @Param("assigneeId") String assigneeId);

    /**
     * The period of one item of the workspace, without loading the row (an adjustment reads its source item's period to lock
     * it before reading the item itself).
     */
    @Query("SELECT i.payrollPeriodId FROM PayrollPeriodItem i WHERE i.id = :id AND i.workspaceId = :workspaceId")
    Optional<String> findPayrollPeriodIdOfItem(@Param("id") String id, @Param("workspaceId") String workspaceId);

    /** The TASK item of a task, in whatever period (at most one, ever — V82 partial unique). */
    Optional<PayrollPeriodItem> findByTaskIdAndKind(String taskId, PayrollPeriodItemKind kind);

    /** The adjustment already made against {@code sourceItemId} (at most one — V82 partial unique; 2nd make-up refused). */
    Optional<PayrollPeriodItem> findBySourceItemIdAndKind(String sourceItemId, PayrollPeriodItemKind kind);

    boolean existsByWorkspaceIdAndPayrollPeriodId(String workspaceId, String payrollPeriodId);

    /**
     * Round E (Monthly rank): does the period hold a snapshot row of {@code kind} that V82 rebuilt from the old app's data
     * ({@code reconstructed}) — i.e. was the period locked in the old app.
     */
    boolean existsByWorkspaceIdAndPayrollPeriodIdAndKindAndReconstructedTrue(String workspaceId, String payrollPeriodId,
                                                                              PayrollPeriodItemKind kind);

    /**
     * Lock guard (plan §4.5, §5 first row): which of {@code taskIds} already hold a TASK item — in ANY period. Should be none
     * when everything goes through the API (a snapshotted task never leaves its LOCKED/CLOSED period); the Lock refuses
     * rather than trip the global partial unique {@code PayrollPeriodItem_taskId_task_key} with a 500.
     */
    @xyz.hustlytasker.common.repository.CrossWorkspaceQuery("Lock guard (payroll period round A): the V82 partial unique on taskId "
            + "is global, so the check is too; the ids come from the period's own tasks, already scoped to the caller's workspace.")
    @Query("SELECT i.taskId FROM PayrollPeriodItem i WHERE i.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.TASK "
            + "AND i.taskId IN :taskIds")
    List<String> findTaskIdsHoldingTaskItem(@Param("taskIds") java.util.Collection<String> taskIds);

    /** Period list quick totals: per period of the workspace, its TASK pay and ADJUSTMENT pay in dong (one GROUP BY). */
    @Query("SELECT i.payrollPeriodId AS payrollPeriodId, "
            + "COALESCE(SUM(CASE WHEN i.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.TASK THEN i.valueVnd ELSE 0 END), 0) AS taskTotal, "
            + "COALESCE(SUM(CASE WHEN i.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.ADJUSTMENT THEN i.valueVnd ELSE 0 END), 0) AS adjustmentTotal "
            + "FROM PayrollPeriodItem i WHERE i.workspaceId = :workspaceId GROUP BY i.payrollPeriodId")
    List<PeriodItemTotals> sumByPeriodForWorkspace(@Param("workspaceId") String workspaceId);

    interface PeriodItemTotals {
        String getPayrollPeriodId();

        BigDecimal getTaskTotal();

        BigDecimal getAdjustmentTotal();
    }

    /**
     * Unlock guard (plan §5 H4): an adjustment of ANY period points at an item of this period — unlocking would delete
     * that item (the FK would refuse it anyway).
     */
    @Query("SELECT count(a) > 0 FROM PayrollPeriodItem a WHERE a.workspaceId = :workspaceId "
            + "AND a.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.ADJUSTMENT AND a.sourceItemId IN "
            + "(SELECT i.id FROM PayrollPeriodItem i WHERE i.workspaceId = :workspaceId AND i.payrollPeriodId = :payrollPeriodId)")
    boolean existsAdjustmentAgainstPeriod(@Param("workspaceId") String workspaceId,
                                          @Param("payrollPeriodId") String payrollPeriodId);

    /**
     * Discrepancies (plan §4.5): the adjustments (of any period) made against the items of this period — one query instead of
     * one {@link #findBySourceItemIdAndKind} per item, so the list shows which changes were already made up for.
     */
    @Query("SELECT a FROM PayrollPeriodItem a WHERE a.workspaceId = :workspaceId "
            + "AND a.kind = xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.ADJUSTMENT AND a.sourceItemId IN "
            + "(SELECT i.id FROM PayrollPeriodItem i WHERE i.workspaceId = :workspaceId AND i.payrollPeriodId = :payrollPeriodId)")
    List<PayrollPeriodItem> findAdjustmentsAgainstPeriod(@Param("workspaceId") String workspaceId,
                                                         @Param("payrollPeriodId") String payrollPeriodId);

    /** Unlock: drop the period's TASK snapshot (its ADJUSTMENTs stay — they were made while OPEN and outlive a re-lock). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM PayrollPeriodItem i WHERE i.workspaceId = :workspaceId AND i.payrollPeriodId = :payrollPeriodId "
            + "AND i.kind = :kind")
    int deleteByWorkspaceIdAndPayrollPeriodIdAndKind(@Param("workspaceId") String workspaceId,
                                                     @Param("payrollPeriodId") String payrollPeriodId,
                                                     @Param("kind") PayrollPeriodItemKind kind);

    /**
     * WorkspaceHardDeletedEvent — every row of the workspace (before its periods). ONE bulk statement on purpose: an
     * adjustment and the item it points at go together (the self-FK is checked at the end of the statement); a derived
     * delete would remove them row by row and could trip it.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM PayrollPeriodItem i WHERE i.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") String workspaceId);

    interface AssigneeItemTotals {
        String getAssigneeId();

        BigDecimal getTaskTotal();

        BigDecimal getAdjustmentTotal();

        Long getTaskCount();
    }

    // ---- Close (plan §2.1, §4.5; review fix ka-final) -------------------------------------------------------------------
    // A period, once closed, holds the work it paid. Close MOVES (relabels to the OPEN period the admin picks — 1605 without
    // one) every task of the period that its snapshot does not hold and that can still be paid: not cancelled, and either not
    // Completed, or Completed with an editor but without a TASK item of this period (a legacy snapshot cut at the editor's
    // payment, an editor added after the Lock). It KEEPS the tasks the snapshot holds and the Completed tasks without an
    // editor (nothing to pay; their billing month stays). Cancelled tasks it DETACHES (no period: a restored one shows in
    // "Tasks without a period" and is given an open period there — nothing ever works on inside a CLOSED period unpaid).
    // On an OPEN period the same rule gives what a Close would move after a Lock now (no item yet: a Completed task with an
    // editor would be snapshotted).

    /** Tasks the Close of their period would move — see above. {@code p} is the task's period. */
    String CLOSE_MOVES = "t.status NOT IN :cancelled "
            + "AND (t.status NOT IN :completed OR (t.assigneeId IS NOT NULL AND p.status <> :open)) "
            + "AND NOT EXISTS (SELECT 1 FROM PayrollPeriodItem i WHERE i.taskId = t.id AND i.kind = :taskKind "
            + "AND i.payrollPeriodId = t.payrollPeriodId)";

    /** Period list: per period of the workspace, how many tasks its Close would move (a period without any has no row). */
    @Query("SELECT t.payrollPeriodId AS payrollPeriodId, COUNT(t) AS taskCount FROM Task t, PayrollPeriod p "
            + "WHERE p.id = t.payrollPeriodId AND p.workspaceId = :workspaceId AND t.workspaceId = :workspaceId AND "
            + CLOSE_MOVES + " GROUP BY t.payrollPeriodId")
    List<PeriodTaskCount> countTasksCloseWouldMoveByPeriod(@Param("workspaceId") String workspaceId,
                                                           @Param("cancelled") java.util.Collection<String> cancelled,
                                                           @Param("completed") java.util.Collection<String> completed,
                                                           @Param("open") xyz.hustlytasker.payroll.entity.PayrollPeriodStatus open,
                                                           @Param("taskKind") PayrollPeriodItemKind taskKind);

    /** One period's {@link #countTasksCloseWouldMoveByPeriod} (Salary page, Close's 1605 count). */
    @Query("SELECT COUNT(t) FROM Task t, PayrollPeriod p WHERE p.id = t.payrollPeriodId AND t.workspaceId = :workspaceId "
            + "AND t.payrollPeriodId = :payrollPeriodId AND " + CLOSE_MOVES)
    long countTasksCloseWouldMove(@Param("workspaceId") String workspaceId,
                                  @Param("payrollPeriodId") String payrollPeriodId,
                                  @Param("cancelled") java.util.Collection<String> cancelled,
                                  @Param("completed") java.util.Collection<String> completed,
                                  @Param("open") xyz.hustlytasker.payroll.entity.PayrollPeriodStatus open,
                                  @Param("taskKind") PayrollPeriodItemKind taskKind);

    /** The ids {@link #moveTasksAtClose} relabels (the Close's audit trail). */
    @Query("SELECT t.id FROM Task t, PayrollPeriod p WHERE p.id = t.payrollPeriodId AND t.workspaceId = :workspaceId "
            + "AND t.payrollPeriodId = :payrollPeriodId AND " + CLOSE_MOVES + " ORDER BY t.id")
    List<String> findTaskIdsCloseWouldMove(@Param("workspaceId") String workspaceId,
                                           @Param("payrollPeriodId") String payrollPeriodId,
                                           @Param("cancelled") java.util.Collection<String> cancelled,
                                           @Param("completed") java.util.Collection<String> completed,
                                           @Param("open") xyz.hustlytasker.payroll.entity.PayrollPeriodStatus open,
                                           @Param("taskKind") PayrollPeriodItemKind taskKind);

    /**
     * Close of a LOCKED period: relabel {@link #CLOSE_MOVES}'s tasks to {@code toPeriodId} (the label only, never a copy — paid
     * once). The predicate is CLOSE_MOVES with the period known not OPEN. Bumps each moved task's version.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.payrollPeriodId = :toPeriodId, t.updatedAt = CURRENT_TIMESTAMP, t.version = t.version + 1 "
            + "WHERE t.workspaceId = :workspaceId AND t.payrollPeriodId = :fromPeriodId AND t.status NOT IN :cancelled "
            + "AND (t.status NOT IN :completed OR t.assigneeId IS NOT NULL) "
            + "AND NOT EXISTS (SELECT 1 FROM PayrollPeriodItem i WHERE i.taskId = t.id AND i.kind = :taskKind "
            + "AND i.payrollPeriodId = :fromPeriodId)")
    int moveTasksAtClose(@Param("workspaceId") String workspaceId,
                         @Param("fromPeriodId") String fromPeriodId,
                         @Param("toPeriodId") String toPeriodId,
                         @Param("cancelled") java.util.Collection<String> cancelled,
                         @Param("completed") java.util.Collection<String> completed,
                         @Param("taskKind") PayrollPeriodItemKind taskKind);

    /** The cancelled tasks {@link #detachCancelledTasksAtClose} lets go of (audit trail). */
    @Query("SELECT t.id FROM Task t WHERE t.workspaceId = :workspaceId AND t.payrollPeriodId = :payrollPeriodId "
            + "AND t.status IN :cancelled AND NOT EXISTS (SELECT 1 FROM PayrollPeriodItem i WHERE i.taskId = t.id "
            + "AND i.kind = :taskKind AND i.payrollPeriodId = :payrollPeriodId) ORDER BY t.id")
    List<String> findCancelledTaskIdsToDetach(@Param("workspaceId") String workspaceId,
                                              @Param("payrollPeriodId") String payrollPeriodId,
                                              @Param("cancelled") java.util.Collection<String> cancelled,
                                              @Param("taskKind") PayrollPeriodItemKind taskKind);

    /** Close: the period's cancelled tasks (none is in its snapshot) leave it — no period. Bumps each task's version. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.payrollPeriodId = null, t.updatedAt = CURRENT_TIMESTAMP, t.version = t.version + 1 "
            + "WHERE t.workspaceId = :workspaceId AND t.payrollPeriodId = :payrollPeriodId AND t.status IN :cancelled "
            + "AND NOT EXISTS (SELECT 1 FROM PayrollPeriodItem i WHERE i.taskId = t.id AND i.kind = :taskKind "
            + "AND i.payrollPeriodId = :payrollPeriodId)")
    int detachCancelledTasksAtClose(@Param("workspaceId") String workspaceId,
                                    @Param("payrollPeriodId") String payrollPeriodId,
                                    @Param("cancelled") java.util.Collection<String> cancelled,
                                    @Param("taskKind") PayrollPeriodItemKind taskKind);

    /**
     * Remove-member warning (review fix ka-final): one editor's Completed tasks of a LOCKED/CLOSED period that the period's
     * snapshot does not hold (a legacy snapshot cut at their payment, an editor set after the Lock) — owed, and paid only once
     * Close moves them to an open period, so a PAID row in this period does not settle them.
     */
    @Query("SELECT COUNT(t) AS taskCount, COALESCE(SUM(t.value), 0) AS totalValue FROM Task t "
            + "WHERE t.workspaceId = :workspaceId AND t.payrollPeriodId = :payrollPeriodId AND t.assigneeId = :assigneeId "
            + "AND t.status IN :completed AND NOT EXISTS (SELECT 1 FROM PayrollPeriodItem i WHERE i.taskId = t.id "
            + "AND i.kind = :taskKind AND i.payrollPeriodId = :payrollPeriodId)")
    TaskCountAndValue sumCompletedTasksOutsideSnapshot(@Param("workspaceId") String workspaceId,
                                                       @Param("payrollPeriodId") String payrollPeriodId,
                                                       @Param("assigneeId") String assigneeId,
                                                       @Param("completed") java.util.Collection<String> completed,
                                                       @Param("taskKind") PayrollPeriodItemKind taskKind);

    interface PeriodTaskCount {
        String getPayrollPeriodId();

        Long getTaskCount();
    }

    interface TaskCountAndValue {
        Long getTaskCount();

        BigDecimal getTotalValue();
    }
}
