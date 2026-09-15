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

    // Cluster 1 (msg#5/#6) — mọi payment đã ghi nhận của một cycle, để render cùng danh sách editor.
    List<Payroll> findByWorkspaceIdAndMonthAndYear(String workspaceId, Integer month, Integer year);

    // revertMonthlyBonus/calculateMonthlyBonus — cycle còn dòng payment nào thì không được mở khoá hay tính lại bonus.
    boolean existsByWorkspaceIdAndMonthAndYear(String workspaceId, Integer month, Integer year);

    // GET /api/v1/users/me/payroll — mọi dòng lương của MỘT người, mọi workspace, mới nhất trước.
    @CrossWorkspaceQuery("Lịch sử lương của CHÍNH người gọi trên mọi workspace: PayrollQueryServiceImpl.getMyPayrollHistory truyền "
            + "userId = id đã xác thực, không nhận id từ request — trục scope là chủ sở hữu dòng, không phải workspace.")
    List<Payroll> findByUserIdOrderByYearDescMonthDesc(String userId);

    // msg#38 (upsert) / msg#45 (revert) — 1 dòng theo unique key, service tự find-or-create rồi save.
    Optional<Payroll> findByUserIdAndMonthAndYearAndWorkspaceId(String userId, Integer month, Integer year,
                                                                 String workspaceId);

    // AF F4 (AF-16) — PayrollCycleGateQueryAdapter: assignee đã được trả lương kỳ này chưa. Lọc status tường minh dù hàng vắng mặt mới
    // là UNPAID (msg#46): đừng để một hàng UNPAID di sản khoá tiền task.
    boolean existsByUserIdAndMonthAndYearAndWorkspaceIdAndStatus(String userId, Integer month, Integer year, String workspaceId,
                                                                 String status);

    // msg#46 — hard delete thật (KHÔNG set status='UNPAID'), absence-là-UNPAID theo state diagram §4.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByUserIdAndMonthAndYearAndWorkspaceId(String userId, Integer month, Integer year, String workspaceId);

    // WorkspaceHardDeletedEvent (F02 debt, §0/§5) — TOÀN BỘ cycle của workspace bị xoá cứng, không chỉ
    // một cycle. `workspaceId` FK là ON DELETE RESTRICT nên Workspace không xoá cứng được cho tới khi
    // bảng này rỗng cho workspace đó.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);
}
