package xyz.hustlytasker.task.rank;

import java.util.Optional;

/**
 * AF F4 (AF-16, Q-AF-8 = (a), 2026-09-14) — port thứ hai của {@code task.rank}, cùng khuôn {@link MonthlyRankQuery}: {@code task} hỏi
 * "kỳ lương này đã đóng với task này chưa" mà không phụ thuộc {@code payroll} (cạnh {@code payroll -> task} đã có, chiều ngược sẽ đóng
 * vòng). Bean implement: {@code xyz.hustlytasker.payroll.rank.PayrollCycleGateQueryAdapter}.
 *
 * <p>"Đóng" có hai nghĩa vì hai hành động khác nhau bật chúng: tính thưởng bật {@code PayrollLock.isLocked} (cả kỳ), xác nhận trả lương
 * ghi {@code Payroll} PAID (từng người). Một task có thể vướng cờ này mà không vướng cờ kia, nên phải hỏi cả hai.
 *
 * <p>Caller truyền kỳ đã đọc từ {@code Workspace.cycleMonth/cycleYear} — workspace chưa có kỳ thì caller không hỏi (không kỳ nào để đóng).
 */
public interface PayrollCycleGateQuery {

    enum Closure {
        /** {@code PayrollLock.isLocked} của kỳ — chặn mọi task của workspace. */
        CYCLE_LOCKED,
        /** Assignee của task đã có {@code Payroll} PAID trong kỳ — chỉ chặn task của người đó. */
        ASSIGNEE_PAID
    }

    /**
     * Lý do không được sửa tiền task của {@code assigneeId} (null = task chưa giao — chỉ khoá cả kỳ mới chặn) trong kỳ
     * {@code month/year} của {@code workspaceId}; rỗng = còn sửa được.
     */
    Optional<Closure> moneyEditClosure(String workspaceId, int month, int year, String assigneeId);
}
