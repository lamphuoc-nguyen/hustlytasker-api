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

    // Dời nguyên tên từ task.rank.repository.MonthlyRankRepository — KHÔNG đổi tên, hai guard Rank D
    // (nay qua MonthlyRankQueryAdapter) phụ thuộc đúng chữ ký này. D11: OrderBy hiện không quyết định
    // gì (mỗi (userId, workspaceId) chỉ có đúng 1 dòng, đo trên Neon) nhưng vẫn giữ để đúng ngữ nghĩa
    // "mới nhất" nếu tương lai một (userId, workspaceId) có nhiều dòng qua nhiều cycle.
    Optional<MonthlyRank> findFirstByUserIdAndWorkspaceIdOrderByYearDescMonthDesc(String userId, String workspaceId);

    // msg#25 (đọc lại rank vừa tính để trả response) — cùng cycle key với PayrollLock/MonthlyBonus.
    List<MonthlyRank> findByWorkspaceIdAndMonthAndYear(String workspaceId, Integer month, Integer year);

    // msg#24 — xoá rank cũ của cycle trước khi createMany rank mới (D8 shadow mode: recalculation ghi
    // đè UNRANKED lên rank cũ, xem cảnh báo D8 "amended" trong checklist).
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceIdAndMonthAndYear(String workspaceId, Integer month, Integer year);

    /**
     * D10 backfill — chạy SAU khi {@code PayrollLock} của cycle đã {@code upsert} xong (bước cuối
     * transaction), gán {@code payrollLockId} cho mọi dòng rank vừa {@code createMany} ở msg#25 (lúc
     * tạo, cột này luôn NULL vì FK target chưa tồn tại — D10). Có {@code workspaceId} trong
     * {@code WHERE} dù {@code @Modifying} này không trả về nhiều dòng qua Java, để thoả
     * {@code WorkspaceScopedRepositoryTest} (yêu cầu mọi {@code @Modifying} không id-scoped phải lọc
     * {@code workspaceId}) và, quan trọng hơn test, để KHÔNG backfill nhầm dòng rank của workspace khác
     * nếu {@code month}/{@code year} trùng giữa hai workspace.
     *
     * <p><b>OC D8 (OPEN_ITEMS N22) — {@code flushAutomatically = true}:</b> caller duy nhất ({@code PayrollBonusServiceImpl.calculate})
     * vừa {@code set…}/{@code save()} {@code PayrollLock} ngay trước khi gọi câu này — đúng hình dạng "sửa rồi gọi trong cùng
     * transaction" của N22. Không flush thì {@code clear()} vứt thay đổi chưa ghi của lock. Hôm nay nó chỉ sống sót vì cùng
     * transaction còn INSERT {@code MonthlyRank} đang chờ và Hibernate auto-flush toàn bộ khi bảng của câu UPDATE trùng bảng có
     * thay đổi chờ — {@code PayrollLockBackfillFlushIntegrationTest} tái hiện đúng ca không có INSERT nào che.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE MonthlyRank m SET m.payrollLockId = :payrollLockId " +
            "WHERE m.workspaceId = :workspaceId AND m.month = :month AND m.year = :year")
    int backfillPayrollLockId(@Param("workspaceId") String workspaceId,
                               @Param("month") Integer month,
                               @Param("year") Integer year,
                               @Param("payrollLockId") String payrollLockId);
}
