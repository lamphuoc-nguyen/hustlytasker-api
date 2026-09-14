package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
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

    // msg#24 (xoá trước khi tính lại) và msg#52 (revertMonthlyBonus) — cùng phương thức, hai call site.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceIdAndMonthAndYear(String workspaceId, Integer month, Integer year);

    // WorkspaceHardDeletedEvent (F02 debt) — TOÀN BỘ cycle, cùng lý do PayrollRepository.deleteByWorkspaceId.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);
}
