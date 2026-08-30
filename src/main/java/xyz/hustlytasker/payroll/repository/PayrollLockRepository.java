package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.entity.PayrollLock;

import java.util.Optional;

@Repository
public interface PayrollLockRepository extends JpaRepository<PayrollLock, String> {

    // msg#14 (fast-path pre-check, NGOÀI transaction) / msg#22 (re-check thật, TRONG transaction sau
    // acquireAdvisoryLock) / msg#35, #43 (confirm/revert đọc trạng thái khoá). Cả bốn call site dùng
    // chung method này — khác biệt là CÓ hay KHÔNG advisory lock giữ trước khi gọi, không phải query
    // khác nhau.
    Optional<PayrollLock> findByMonthAndYearAndWorkspaceId(Integer month, Integer year, String workspaceId);

    // msg#52 (revertMonthlyBonus) — xoá dòng lock là hành động MỞ khoá cycle (state diagram §4).
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByMonthAndYearAndWorkspaceId(Integer month, Integer year, String workspaceId);

    // WorkspaceHardDeletedEvent (F02 debt) — TOÀN BỘ cycle, cùng lý do PayrollRepository.deleteByWorkspaceId.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);

    /**
     * {@code pg_advisory_xact_lock}: tự giải phóng khi transaction hiện tại commit/rollback. Tiền tố
     * key {@code "payroll:cycle:"} theo đúng tiền lệ DUY NHẤT trong repo — {@code ShareLinkRepository}
     * (F07 C2) dùng {@code "review:share:"} vì {@code hashtext} là MỘT namespace 32-bit dùng chung cho
     * MỌI advisory lock của cả dự án; thiếu tiền tố là một collision âm thầm với khoá không liên quan.
     * Key thật: {@code "payroll:cycle:" + workspaceId + ":" + year + ":" + month} (service ghép).
     *
     * <p>msg#21's chú thích riêng trên diagram — "re-check PayrollLock TRONG transaction chống 2 admin
     * bấm cùng lúc" — nghĩa là gọi method này TRƯỚC {@link #findByMonthAndYearAndWorkspaceId}, không
     * phải sau: lock giữ chỗ trước, re-check đọc SAU khi đã chắc không có racer nào khác đang giữ cùng
     * lock.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireAdvisoryLock(@Param("key") String key);
}
