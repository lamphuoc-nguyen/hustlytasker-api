package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.payroll.entity.ErrorLog;

import java.util.List;

/**
 * Read-only theo thiết kế (xem javadoc {@link ErrorLog}) — không có bất kỳ phương thức ghi/{@code
 * @Modifying} nào, cùng kỷ luật {@code AuditLogRepository} của F11 (cho tới khi có ai quyết định ghi
 * thật, đó là một quyết định phạm vi riêng chứ không phải bổ sung âm thầm).
 */
@Repository
public interface ErrorLogRepository extends JpaRepository<ErrorLog, String> {

    /**
     * msg#18 — tổng {@code calculatedScore} (penalty) theo {@code userId} cho một cycle. "Cho một
     * cycle" = lọc {@code workspaceId} (D11: 1 Workspace = 1 cycle trong data model này), KHÔNG lọc
     * theo khoảng ngày — bảng không có cột {@code month}/{@code year}.
     */
    @Query("SELECT e.userId AS userId, COALESCE(SUM(e.calculatedScore), 0) AS totalPenalty " +
            "FROM ErrorLog e WHERE e.workspaceId = :workspaceId GROUP BY e.userId")
    List<UserPenaltyProjection> sumCalculatedScoreByUserIdForWorkspace(@Param("workspaceId") String workspaceId);

    interface UserPenaltyProjection {
        String getUserId();

        Integer getTotalPenalty();
    }
}
