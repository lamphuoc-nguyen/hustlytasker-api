package xyz.hustlytasker.task.rank;

import java.util.Optional;

/**
 * AF F4 (AF-16, Q-AF-8 = (a), 2026-09-14) — port thứ hai của {@code task.rank}, cùng khuôn {@code MonthlyRankQuery} (gỡ ở round A2): {@code task} hỏi
 * "kỳ lương này đã đóng với task này chưa" mà không phụ thuộc {@code payroll} (cạnh {@code payroll -> task} đã có, chiều ngược sẽ đóng
 * vòng). Bean implement: {@code xyz.hustlytasker.payroll.rank.PayrollCycleGateQueryAdapter}.
 *
 * <p>"Đóng" có hai nghĩa vì hai hành động khác nhau bật chúng: Lock ("Calculate bonuses") đưa kỳ sang LOCKED (cả kỳ, và CLOSED sau
 * đó), xác nhận trả lương ghi {@code Payroll} PAID (từng người). Một task có thể vướng cờ này mà không vướng cờ kia, nên phải hỏi cả hai.
 *
 * <p><b>Payroll period round A (KE-HOACH-KY-LUONG §4.3):</b> kỳ là {@code Task.payrollPeriodId}, không còn
 * {@code Workspace.cycleMonth/cycleYear} — task không có kỳ thì caller không hỏi (không kỳ nào để đóng).
 */
public interface PayrollCycleGateQuery {

    enum Closure {
        /** Kỳ của task đang LOCKED hoặc CLOSED — chặn mọi task của kỳ (1197). */
        CYCLE_LOCKED,
        /** Assignee của task đã có {@code Payroll} PAID trong kỳ của task — chỉ chặn task của người đó (1348). */
        ASSIGNEE_PAID
    }

    /**
     * Lý do không được sửa tiền một task của kỳ {@code payrollPeriodId} giao cho {@code assigneeId} (null = task chưa giao — chỉ khoá
     * cả kỳ mới chặn); rỗng = còn sửa được. {@code payrollPeriodId} null (task không có kỳ) hoặc không tồn tại ⇒ rỗng.
     */
    Optional<Closure> moneyEditClosure(String payrollPeriodId, String assigneeId);
}
