package xyz.hustlytasker.payroll.rank;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.task.rank.PayrollCycleGateQuery;

import java.util.Optional;

/**
 * AF F4 — implementation duy nhất của {@link PayrollCycleGateQuery}, phía module sở hữu {@code PayrollLock}/{@code Payroll}. Cùng khuôn
 * {@link MonthlyRankQueryAdapter}; xem javadoc của port.
 *
 * <p>Đọc không khoá: một lượt chốt thưởng/trả lương commit chen giữa lúc hỏi và lúc task ghi vẫn lọt — cùng độ hở với đường xác nhận trả
 * lương đọc {@code PayrollLock} ngoài advisory lock ({@code PayrollPaymentServiceImpl.requireCycleNotLocked}). Chốt này chặn thao tác
 * tay sau khi kỳ đã đóng, không phải một hàng rào đồng thời.
 */
@Component
@RequiredArgsConstructor
public class PayrollCycleGateQueryAdapter implements PayrollCycleGateQuery {

    private final PayrollLockRepository payrollLockRepository;
    private final PayrollRepository payrollRepository;

    @Override
    public Optional<Closure> moneyEditClosure(String workspaceId, int month, int year, String assigneeId) {
        boolean locked = payrollLockRepository.findByMonthAndYearAndWorkspaceId(month, year, workspaceId)
                .map(lock -> Boolean.TRUE.equals(lock.getIsLocked()))
                .orElse(false);
        if (locked) {
            return Optional.of(Closure.CYCLE_LOCKED);
        }
        if (assigneeId != null && payrollRepository.existsByUserIdAndMonthAndYearAndWorkspaceIdAndStatus(
                assigneeId, month, year, workspaceId, Payroll.STATUS_PAID)) {
            return Optional.of(Closure.ASSIGNEE_PAID);
        }
        return Optional.empty();
    }
}
