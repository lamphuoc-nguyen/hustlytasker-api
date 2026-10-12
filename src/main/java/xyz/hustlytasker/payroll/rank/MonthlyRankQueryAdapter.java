package xyz.hustlytasker.payroll.rank;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.task.rank.MonthlyRankQuery;

import java.util.EnumSet;
import java.util.Set;

/**
 * D1 — implementation duy nhất của {@link MonthlyRankQuery}, phía {@code payroll} (module sở hữu
 * {@code MonthlyRank} thật). Xem javadoc {@link MonthlyRankQuery} cho lý do pattern này tồn tại.
 *
 * <p><b>Payroll period round A (KE-HOACH-KY-LUONG §4.3):</b> "rank mới nhất" = dòng {@code MonthlyRank} của người đó trong kỳ
 * LOCKED/CLOSED MỚI NHẤT của workspace (createdAt rồi id giảm dần) — rank chỉ tồn tại từ lúc Lock tới lúc Unlock. Người không có
 * dòng trong kỳ đó (không làm gì kỳ đó) ⇒ {@code null}, không mang rank của kỳ cũ hơn sang.
 */
@Component
@RequiredArgsConstructor
public class MonthlyRankQueryAdapter implements MonthlyRankQuery {

    private static final Set<PayrollPeriodStatus> GRADED = EnumSet.of(PayrollPeriodStatus.LOCKED, PayrollPeriodStatus.CLOSED);

    private final MonthlyRankRepository monthlyRankRepository;
    private final PayrollPeriodRepository payrollPeriodRepository;

    @Override
    public String latestRankFor(String userId, String workspaceId) {
        return payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(workspaceId, GRADED)
                .flatMap(period -> monthlyRankRepository.findByPayrollPeriodIdAndUserId(period.getId(), userId))
                .map(MonthlyRank::getRank)
                .orElse(null);
    }
}
