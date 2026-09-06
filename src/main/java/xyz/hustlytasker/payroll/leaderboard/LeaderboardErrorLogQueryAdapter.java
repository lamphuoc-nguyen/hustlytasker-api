package xyz.hustlytasker.payroll.leaderboard;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.analytics.errorlog.LeaderboardErrorLogQuery;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * P4 Giai đoạn C ({@code C2b}) — implementation duy nhất của {@link LeaderboardErrorLogQuery}, phía
 * {@code payroll} (module sở hữu {@code ErrorLog} thật). Xem javadoc {@link LeaderboardErrorLogQuery}
 * cho lý do pattern này tồn tại.
 *
 * <p>TÁI DÙNG {@link ErrorLogRepository#sumCalculatedScoreByUserIdForWorkspace} nguyên vẹn (đúng câu
 * query {@code PayrollQueryServiceImpl} đã dùng cho msg#18) thay vì viết thêm một query
 * {@code SELECT DISTINCT userId} riêng — cùng câu {@code GROUP BY} hệ cũ dùng để dựng
 * {@code errorLogsAggregate}, chỉ lấy khoá và bỏ tổng điểm.
 */
@Component
@RequiredArgsConstructor
public class LeaderboardErrorLogQueryAdapter implements LeaderboardErrorLogQuery {

    private final ErrorLogRepository errorLogRepository;

    @Override
    public Set<String> userIdsWithErrorLogs(String workspaceId) {
        return errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(workspaceId).stream()
                .map(ErrorLogRepository.UserPenaltyProjection::getUserId)
                .collect(Collectors.toSet());
    }
}
