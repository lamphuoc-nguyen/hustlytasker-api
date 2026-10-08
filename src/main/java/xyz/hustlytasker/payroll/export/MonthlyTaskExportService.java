package xyz.hustlytasker.payroll.export;

import java.time.YearMonth;

/**
 * BG5 (2026-09-15) — "xuất lương XLSX" trên bảng giá ({@code PAYROLL_EXPORT}, Agency/Scale). Thứ hệ cũ thực sự giao là
 * <b>backup task theo tháng của một workspace</b> ({@code api/exports/monthly-tasks-xlsx}: sheet Tasks 15 cột + Summary),
 * gọi từ trang payroll — Java làm đúng luồng đó (BG-9), đặt tên theo nội dung thật.
 *
 * <p>Guard (D-BG-9): workspace ADMIN, rồi {@code requireFeature(profileId, "PAYROLL_EXPORT")} (1272 khi cưỡng chế),
 * rate limit ở controller. Tháng (D-BG-10): {@code month} truyền vào, hoặc đọc {@code M/YYYY} từ tên workspace, không có ⇒ 1359.
 */
public interface MonthlyTaskExportService {

    /** {@code fileName} đã sạch ký tự cấm (D-BG-12); {@code bytes} là file .xlsx hoàn chỉnh. */
    record ExportFile(String fileName, byte[] bytes) {
    }

    /**
     * @param month {@code null} = suy từ tên workspace
     */
    ExportFile exportMonthlyTasks(String userId, String workspaceId, YearMonth month);
}
