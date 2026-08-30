package xyz.hustlytasker.payroll.rank;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.task.rank.MonthlyRankQuery;

/**
 * D1 — implementation duy nhất của {@link MonthlyRankQuery}, phía {@code payroll} (module sở hữu
 * {@code MonthlyRank} thật). Xem javadoc {@link MonthlyRankQuery} cho lý do pattern này tồn tại.
 */
@Component
@RequiredArgsConstructor
public class MonthlyRankQueryAdapter implements MonthlyRankQuery {

    private final MonthlyRankRepository monthlyRankRepository;

    @Override
    public String latestRankFor(String userId, String workspaceId) {
        return monthlyRankRepository
                .findFirstByUserIdAndWorkspaceIdOrderByYearDescMonthDesc(userId, workspaceId)
                .map(MonthlyRank::getRank)
                .orElse(null);
    }
}
