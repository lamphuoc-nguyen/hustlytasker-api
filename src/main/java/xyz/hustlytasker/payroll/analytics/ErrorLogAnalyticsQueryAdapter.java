package xyz.hustlytasker.payroll.analytics;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.analytics.errorlog.ErrorLogAnalyticsQuery;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;

import java.util.List;

/**
 * P4 Giai đoạn D ({@code D2}) — implementation duy nhất của {@link ErrorLogAnalyticsQuery}, phía
 * {@code payroll} (module sở hữu bảng {@code ErrorLog} thật). Xem javadoc của interface cho lý do
 * pattern port/adapter này tồn tại và vì sao chiều cạnh là {@code payroll -> analytics::errorlog}.
 *
 * <p>Đặt ở package {@code payroll.analytics} chứ không nối thêm vào {@code payroll.leaderboard} (nơi
 * {@code LeaderboardErrorLogQueryAdapter} của Giai đoạn C đang ở): tên package nói adapter này phục
 * vụ MÀN NÀO. Hai adapter, hai màn hình, hai hợp đồng — gộp chung sẽ làm mất đúng thông tin đó.
 */
@Component
@RequiredArgsConstructor
public class ErrorLogAnalyticsQueryAdapter implements ErrorLogAnalyticsQuery {

    private final ErrorLogRepository errorLogRepository;

    @Override
    public List<UserPenalty> sumPenaltyByUserId(String workspaceId) {
        return errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(workspaceId).stream()
                .map(p -> new UserPenalty(p.getUserId(), p.getTotalPenalty() == null ? 0L : p.getTotalPenalty()))
                .toList();
    }

    @Override
    public List<ErrorPenalty> sumByErrorIdForUser(String workspaceId, String userId) {
        return errorLogRepository.sumByErrorIdForUserAndWorkspace(workspaceId, userId).stream()
                .map(p -> new ErrorPenalty(
                        p.getErrorId(),
                        p.getTotalFrequency() == null ? 0L : p.getTotalFrequency(),
                        p.getTotalPenalty() == null ? 0L : p.getTotalPenalty()))
                .toList();
    }

    @Override
    public long sumPenaltyForUser(String workspaceId, String userId) {
        return errorLogRepository.sumCalculatedScoreForUserAndWorkspace(workspaceId, userId);
    }

    @Override
    public List<ErrorLogRow> findLogsForUser(String workspaceId, String userId) {
        return errorLogRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtDescIdDesc(workspaceId, userId)
                .stream()
                .map(e -> new ErrorLogRow(
                        e.getId(),
                        e.getTaskId(),
                        e.getErrorId(),
                        e.getFrequency() == null ? 0L : e.getFrequency(),
                        e.getCalculatedScore() == null ? 0L : e.getCalculatedScore(),
                        e.getDetectedById(),
                        e.getCreatedAt()))
                .toList();
    }

    /**
     * {@code D6}. {@link Propagation#MANDATORY} có chủ đích: lệnh xoá này CHỈ được phép chạy bên
     * trong transaction của nghiệp vụ ở {@code analytics}, vì luật P7 F1 vế (b) — lời gọi audit để
     * TRẦN chỉ có tác dụng khi việc ném thật sự rollback được lệnh xoá. Nếu một caller tương lai gọi
     * thẳng adapter này ngoài transaction, Spring ném ngay thay vì âm thầm commit một lệnh xoá mà
     * dòng audit không còn cứu được — cùng cái bẫy mà ba dòng "bọc — (b)" trong bảng của
     * {@code AuditLogService} đang mắc.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean deleteErrorLog(String workspaceId, String errorLogId) {
        return errorLogRepository.deleteByIdAndWorkspaceId(errorLogId, workspaceId) == 1;
    }
}
