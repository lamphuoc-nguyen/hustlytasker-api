package xyz.hustlytasker.payroll.rank;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.task.rank.PayrollCycleGateQuery;

import java.util.Optional;

/**
 * AF F4 — implementation duy nhất của {@link PayrollCycleGateQuery}, phía module sở hữu {@code PayrollPeriod}/{@code Payroll}. Cùng
 * khuôn {@code MonthlyRankQueryAdapter} (F13 D1, gỡ ở round A2); xem javadoc của port.
 *
 * <p>Payroll period round A: kỳ = {@code PayrollPeriod} của task. LOCKED/CLOSED ⇒ {@link Closure#CYCLE_LOCKED}; assignee có
 * {@code Payroll} PAID trong kỳ đó ⇒ {@link Closure#ASSIGNEE_PAID} (dòng REVERTED không khoá — đã hoàn tác). Không còn đọc
 * {@code PayrollLock}.
 *
 * <p>Đọc không khoá: một lượt Lock/trả lương commit chen giữa lúc hỏi và lúc task ghi vẫn lọt — chốt này chặn thao tác tay sau khi
 * kỳ đã đóng, không phải một hàng rào đồng thời (CAS version của task là hàng rào đó).
 */
@Component
@RequiredArgsConstructor
public class PayrollCycleGateQueryAdapter implements PayrollCycleGateQuery {

    private final PayrollPeriodRepository payrollPeriodRepository;
    private final PayrollRepository payrollRepository;

    @Override
    public Optional<Closure> moneyEditClosure(String payrollPeriodId, String assigneeId) {
        if (payrollPeriodId == null) {
            return Optional.empty();
        }
        boolean frozen = payrollPeriodRepository.findById(payrollPeriodId)
                .map(period -> period.getStatus().isLockedOrClosed())
                .orElse(false);
        if (frozen) {
            return Optional.of(Closure.CYCLE_LOCKED);
        }
        if (assigneeId != null
                && payrollRepository.existsByPayrollPeriodIdAndUserIdAndStatus(payrollPeriodId, assigneeId, Payroll.STATUS_PAID)) {
            return Optional.of(Closure.ASSIGNEE_PAID);
        }
        return Optional.empty();
    }
}
