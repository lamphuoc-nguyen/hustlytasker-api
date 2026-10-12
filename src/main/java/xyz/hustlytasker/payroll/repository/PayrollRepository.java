package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.payroll.entity.Payroll;

import java.util.List;
import java.util.Optional;

@Repository
public interface PayrollRepository extends JpaRepository<Payroll, String> {

    // Payroll period round A: the cycle-keyed reads/writes (month/year/workspace) are gone with the cycle services; a row is
    // found by its period (below). Legacy rows keep month/year as data only.

    // WorkspaceHardDeletedEvent (F02 debt, §0/§5) — TOÀN BỘ cycle của workspace bị xoá cứng, không chỉ
    // một cycle. `workspaceId` FK là ON DELETE RESTRICT nên Workspace không xoá cứng được cho tới khi
    // bảng này rỗng cho workspace đó.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);

    // ---- Payroll period round A (V81): rows keyed by payrollPeriodId; at most one PAID per (period, user), REVERTED rows
    // stay beside it. ----

    /** Every row of a period (PAID, REVERTED, legacy UNPAID), newest first per editor — Salary page + history. */
    List<Payroll> findByWorkspaceIdAndPayrollPeriodIdOrderByUserIdAscCreatedAtDesc(String workspaceId, String payrollPeriodId);

    /** Every row of one editor in a period, newest first (the PAID one and the REVERTED trail). */
    List<Payroll> findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(String workspaceId, String payrollPeriodId,
                                                                                  String userId);

    /** The editor's PAID row of the period, if any (V81 partial unique: at most one). */
    Optional<Payroll> findFirstByPayrollPeriodIdAndUserIdAndStatus(String payrollPeriodId, String userId, String status);

    /** Gate (1348) and payment checks: the editor has a row in that status in the period. */
    boolean existsByPayrollPeriodIdAndUserIdAndStatus(String payrollPeriodId, String userId, String status);

    /** Unlock (1357) / Delete period (1609): the period has a row in that status / any row at all. */
    boolean existsByWorkspaceIdAndPayrollPeriodIdAndStatus(String workspaceId, String payrollPeriodId, String status);

    boolean existsByWorkspaceIdAndPayrollPeriodId(String workspaceId, String payrollPeriodId);

    /**
     * Workspace hard delete (plan §4.4): the workspace keeps paid history — a PAID row (of a period, or a legacy row without
     * one) refuses the hard delete ({@code PayrollWorkspaceEventListener}, port {@code WorkspaceHardDeleteGuard}).
     */
    boolean existsByWorkspaceIdAndStatus(String workspaceId, String status);

    /** GET /users/me/payroll: the caller's rows on every workspace, newest first (rows of app-made periods have no month). */
    @CrossWorkspaceQuery("Lịch sử lương của CHÍNH người gọi trên mọi workspace (round A, theo kỳ): caller truyền userId = id đã xác "
            + "thực, không nhận id từ request — trục scope là chủ sở hữu dòng, không phải workspace.")
    List<Payroll> findByUserIdOrderByCreatedAtDescIdDesc(String userId);
}
