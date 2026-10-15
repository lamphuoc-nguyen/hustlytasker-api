package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Payroll period round A (V80). "Newest" everywhere = greatest {@code createdAt}, ties by greatest {@code id} (legacy
 * periods of one workspace were created in one statement; V80 staggered them so the workspace's own period is newest).
 *
 * <p>Writes to an existing row go through the {@code cas…} JPQL updates (manual {@code version} CAS, pattern
 * {@code TaskRepository.casSetProjectFolder}): each returns the number of rows changed — 0 means the version moved or the
 * period was not in the expected status, and the caller decides between 1604/1355/version conflict after re-reading.
 */
@Repository
public interface PayrollPeriodRepository extends JpaRepository<PayrollPeriod, String> {

    /** The period, only if it belongs to {@code workspaceId} — empty for an unknown id AND for another workspace's (1603). */
    Optional<PayrollPeriod> findByIdAndWorkspaceId(String id, String workspaceId);

    /** Every period of a workspace, newest first. */
    List<PayrollPeriod> findByWorkspaceIdOrderByCreatedAtDescIdDesc(String workspaceId);

    /** Periods of a workspace in the given statuses, newest first. */
    List<PayrollPeriod> findByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(String workspaceId,
                                                                              Collection<PayrollPeriodStatus> statuses);

    /**
     * The newest period of a workspace in one of {@code statuses}: {@code [OPEN]} = the default period of new tasks;
     * other status sets as needed (round A2: the rank D guard that read {@code [LOCKED, CLOSED]} is gone).
     */
    Optional<PayrollPeriod> findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(String workspaceId,
                                                                                       Collection<PayrollPeriodStatus> statuses);

    /** Name taken in the workspace, ignoring case like the unique index {@code lower(name)} (1606). */
    @Query("SELECT count(p) > 0 FROM PayrollPeriod p WHERE p.workspaceId = :workspaceId AND lower(p.name) = lower(:name)")
    boolean existsByWorkspaceIdAndNameIgnoreCase(@Param("workspaceId") String workspaceId, @Param("name") String name);

    /** {@link #existsByWorkspaceIdAndNameIgnoreCase} for a rename: another period of the workspace holds the name. */
    @Query("SELECT count(p) > 0 FROM PayrollPeriod p WHERE p.workspaceId = :workspaceId AND lower(p.name) = lower(:name) "
            + "AND p.id <> :excludedId")
    boolean existsOtherByWorkspaceIdAndNameIgnoreCase(@Param("workspaceId") String workspaceId, @Param("name") String name,
                                                      @Param("excludedId") String excludedId);

    /** OPEN -> LOCKED (Lock / "Calculate bonuses"), under the period's advisory lock. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PayrollPeriod p SET p.status = xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.LOCKED, "
            + "p.lockedAt = :lockedAt, p.lockedById = :lockedById, p.updatedAt = :lockedAt, p.version = p.version + 1 "
            + "WHERE p.id = :id AND p.version = :expectedVersion "
            + "AND p.status = xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.OPEN")
    int casLock(@Param("id") String id, @Param("lockedAt") LocalDateTime lockedAt, @Param("lockedById") String lockedById,
                @Param("expectedVersion") int expectedVersion);

    /** LOCKED -> OPEN (Unlock / "Revert bonuses"): clears the lock stamp. Only while no Payroll row is PAID (caller, 1357). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PayrollPeriod p SET p.status = xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.OPEN, "
            + "p.lockedAt = null, p.lockedById = null, p.updatedAt = :now, p.version = p.version + 1 "
            + "WHERE p.id = :id AND p.version = :expectedVersion "
            + "AND p.status = xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.LOCKED")
    int casUnlock(@Param("id") String id, @Param("now") LocalDateTime now, @Param("expectedVersion") int expectedVersion);

    /** LOCKED -> CLOSED (Close period). Final: nothing moves a CLOSED period back. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PayrollPeriod p SET p.status = xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.CLOSED, "
            + "p.closedAt = :closedAt, p.closedById = :closedById, p.updatedAt = :closedAt, p.version = p.version + 1 "
            + "WHERE p.id = :id AND p.version = :expectedVersion "
            + "AND p.status = xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.LOCKED")
    int casClose(@Param("id") String id, @Param("closedAt") LocalDateTime closedAt, @Param("closedById") String closedById,
                 @Param("expectedVersion") int expectedVersion);

    /** Rename (any status — the name is a label). A duplicate name surfaces as a unique violation of the V80 index (1606). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PayrollPeriod p SET p.name = :name, p.updatedAt = :now, p.version = p.version + 1 "
            + "WHERE p.id = :id AND p.version = :expectedVersion")
    int casRename(@Param("id") String id, @Param("name") String name, @Param("now") LocalDateTime now,
                  @Param("expectedVersion") int expectedVersion);

    /** Delete period (1609): the caller has checked OPEN and empty; the FKs (RESTRICT) refuse anything it missed. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM PayrollPeriod p WHERE p.id = :id AND p.version = :expectedVersion "
            + "AND p.status = xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.OPEN")
    int casDeleteOpen(@Param("id") String id, @Param("expectedVersion") int expectedVersion);

    /**
     * WorkspaceHardDeletedEvent — after every row referencing the periods is gone (PayrollWorkspaceEventListener: items,
     * Payroll, MonthlyBonus, MonthlyRank, and the tasks detached). One bulk statement.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM PayrollPeriod p WHERE p.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") String workspaceId);

    /**
     * {@code pg_advisory_xact_lock(hashtext(key))} — key {@code PayrollPeriodLocks.key(periodId)} = {@code "payroll:period:" + id}
     * (plan §4.5). Lock, Unlock, Close, payments, revert and adjustments of one period all take it, so they never interleave.
     * Same namespace discipline as {@code PayrollLockRepository.acquireAdvisoryLock} (prefixed keys, one 32-bit space).
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireAdvisoryLock(@Param("key") String key);
}
