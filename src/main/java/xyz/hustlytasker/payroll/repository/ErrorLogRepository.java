package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.payroll.entity.ErrorLog;

import java.util.List;

/**
 * F13 khai file này là <b>chỉ-đọc theo thiết kế</b> và ghi rõ rằng thêm một đường ghi
 * <i>"là một quyết định phạm vi riêng chứ không phải bổ sung âm thầm"</i>.
 *
 * <p><b>P4 Giai đoạn D ({@code D6}, 2026-09-06) LÀ quyết định đó</b>, và nó có phạm vi hẹp đúng một
 * method: {@link #deleteByIdAndWorkspaceId}. Hệ cũ đã có nút "gỡ lỗi" trên màn
 * {@code StaffErrorDetail} từ trước ({@code analytics-actions.removeErrorLog}), nên đây là port một
 * hành vi đang chạy, không phải mở thêm quyền mới. Mọi method GHI thêm sau này phải có một mục
 * checklist tương đương đứng sau nó — đừng nới vì "đã có sẵn một cái rồi".
 */
@Repository
public interface ErrorLogRepository extends JpaRepository<ErrorLog, String> {

    /**
     * msg#18 — tổng {@code calculatedScore} (penalty) theo {@code userId} cho một cycle. "Cho một
     * cycle" = lọc {@code workspaceId} (D11: 1 Workspace = 1 cycle trong data model này), KHÔNG lọc
     * theo khoảng ngày — bảng không có cột {@code month}/{@code year}.
     *
     * <p>P4 dùng lại câu này ở HAI chỗ với hai hợp đồng khác nhau: Giai đoạn C chỉ mượn tập khoá
     * ({@code LeaderboardErrorLogQueryAdapter}, {@code C2b}), Giai đoạn D đọc thật con số cho cột
     * "Tổng Lỗi" ({@code ErrorLogAnalyticsQueryAdapter}, {@code D3}).
     */
    @Query("SELECT e.userId AS userId, COALESCE(SUM(e.calculatedScore), 0) AS totalPenalty " +
            "FROM ErrorLog e WHERE e.workspaceId = :workspaceId GROUP BY e.userId")
    List<UserPenaltyProjection> sumCalculatedScoreByUserIdForWorkspace(@Param("workspaceId") String workspaceId);

    /**
     * Payroll period round A (KE-HOACH-KY-LUONG §4.2 "ErrorLog"): {@link #sumCalculatedScoreByUserIdForWorkspace} for ONE
     * period — the penalties logged on the tasks that carry {@code payrollPeriodId} (joined through {@code ErrorLog.taskId}).
     * Live figure of an OPEN period on the Salary page; the Lock snapshots it into {@code MonthlyRank.totalPenalty}.
     */
    @Query("SELECT e.userId AS userId, COALESCE(SUM(e.calculatedScore), 0) AS totalPenalty "
            + "FROM ErrorLog e, xyz.hustlytasker.task.entity.Task t "
            + "WHERE t.id = e.taskId AND e.workspaceId = :workspaceId AND t.workspaceId = :workspaceId "
            + "AND t.payrollPeriodId = :payrollPeriodId GROUP BY e.userId")
    List<UserPenaltyProjection> sumCalculatedScoreByUserIdForPeriod(@Param("workspaceId") String workspaceId,
                                                                    @Param("payrollPeriodId") String payrollPeriodId);

    /**
     * P4 {@code D2b} — {@code errorLog.groupBy({ by: ['errorId'], where: { userId },
     * _sum: { frequency, calculatedScore } })} của {@code getUserErrorDetails}.
     *
     * <p>⚠️ {@code workspaceId} bắt buộc trong {@code WHERE} dù hệ cũ chỉ viết {@code { userId }}:
     * bộ lọc tenant ở đó do extension của {@code getWorkspacePrisma} chèn vào, vô hình tại chỗ gọi
     * ({@code P4-22}). Một người có thể có sổ lỗi ở nhiều workspace — bỏ mệnh đề này là cộng dồn
     * xuyên tenant.
     */
    @Query("SELECT e.errorId AS errorId, COALESCE(SUM(e.frequency), 0) AS totalFrequency, "
            + "COALESCE(SUM(e.calculatedScore), 0) AS totalPenalty "
            + "FROM ErrorLog e WHERE e.workspaceId = :workspaceId AND e.userId = :userId "
            + "GROUP BY e.errorId")
    List<ErrorPenaltyProjection> sumByErrorIdForUserAndWorkspace(@Param("workspaceId") String workspaceId,
                                                                 @Param("userId") String userId);

    /**
     * P4 {@code E1} — tổng {@code calculatedScore} của MỘT người trong MỘT workspace, đúng
     * {@code errorLog.aggregate({ _sum, where: { userId } })} của {@code getUserPerformanceScore}.
     *
     * <p>KHONG dung lai {@link #sumCalculatedScoreByUserIdForWorkspace} rồi lọc trong Java: câu đó
     * gom TOAN BO workspace rồi mới bỏ đi gần hết, và màn hình gọi nó là trang hồ sơ của một người.
     * {@code COALESCE} ở đây đứng thay {@code || 0} của hệ cũ — {@code SUM} trên tập rỗng trả
     * {@code null}, không phải {@code 0}.
     */
    @Query("SELECT COALESCE(SUM(e.calculatedScore), 0) FROM ErrorLog e "
            + "WHERE e.workspaceId = :workspaceId AND e.userId = :userId")
    long sumCalculatedScoreForUserAndWorkspace(@Param("workspaceId") String workspaceId,
                                                @Param("userId") String userId);

    /**
     * P4 {@code E1} — mọi dòng lỗi của MỘT người trong MỘT workspace, {@code createdAt} giảm dần.
     *
     * <p>⚠️ Trả {@link ErrorLog} nguyên vẹn chứ KHONG nối sang {@code ErrorDictionary}/{@code User}/
     * {@code Task} như hệ cũ làm bằng một {@code include} lồng bốn tầng: {@code ErrorDictionary}
     * thuộc module {@code analytics}, và một câu JPQL nối tới nó từ đây là cạnh module lách qua
     * đường chuỗi ký tự mà {@code ModulithTest} không soi được. Việc nối là của {@code analytics}
     * (xem LUẬT hình dạng ở javadoc {@code ErrorLogAnalyticsQuery}).
     *
     * <p>{@code id} là khoá phá hoà: hệ cũ chỉ sắp theo {@code createdAt}, và nhiều lỗi ghi cùng một
     * lượt mang cùng mốc thời gian.
     */
    List<ErrorLog> findByWorkspaceIdAndUserIdOrderByCreatedAtDescIdDesc(String workspaceId, String userId);

    /**
     * P4 {@code D6} — đường GHI DUY NHẤT của repository này, xem javadoc lớp.
     *
     * <p>⚠️ <b>KHÔNG dùng {@code deleteById}.</b> Mệnh đề {@code workspaceId} là lá chắn IDOR duy
     * nhất của đường này: {@code errorLogId} đến thẳng từ URL người gọi, và một admin hợp lệ của
     * workspace A cầm id của workspace B là kịch bản tấn công rẻ nhất có thể ({@code P4-22}).
     *
     * <p>Xoá CỨNG, không soft-delete — bảng không có cột {@code deletedAt} và hệ cũ cũng xoá cứng.
     * Đó là lý do lời gọi audit ở {@code AnalyticsServiceImpl.removeErrorLog} để TRẦN (luật P7 F1 vế
     * (a): hàng biến mất, không còn vết nào khác kể lại chuyện này).
     *
     * @return số hàng thực sự bị xoá — {@code 0} nghĩa là id không tồn tại HOẶC thuộc workspace
     *         khác, và caller <b>không được</b> phân biệt hai trường hợp đó trong response.
     */
    @Modifying
    @Query("DELETE FROM ErrorLog e WHERE e.id = :id AND e.workspaceId = :workspaceId")
    int deleteByIdAndWorkspaceId(@Param("id") String id, @Param("workspaceId") String workspaceId);

    interface UserPenaltyProjection {
        String getUserId();

        Integer getTotalPenalty();
    }

    interface ErrorPenaltyProjection {
        String getErrorId();

        Long getTotalFrequency();

        Long getTotalPenalty();
    }
}
