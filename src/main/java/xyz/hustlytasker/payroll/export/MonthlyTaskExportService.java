package xyz.hustlytasker.payroll.export;

import java.time.YearMonth;

/**
 * BG5 (2026-09-15) — "xuất lương XLSX" trên bảng giá ({@code PAYROLL_EXPORT}, Agency/Scale). Thứ hệ cũ thực sự giao là
 * <b>backup task theo tháng của một workspace</b> ({@code api/exports/monthly-tasks-xlsx}: sheet Tasks 15 cột + Summary),
 * gọi từ trang payroll — Java làm đúng luồng đó (BG-9), đặt tên theo nội dung thật.
 *
 * <p>Guard (D-BG-9): workspace ADMIN, rồi {@code requireFeature(profileId, "PAYROLL_EXPORT")} (1272 khi cưỡng chế),
 * rate limit ở controller.
 *
 * <p><b>Round B (plan §4.6, 2026-10-13): theo kỳ lương.</b> {@code periodId} thay {@code month}: mọi task của kỳ đó (lưu trữ
 * và huỷ vẫn có — đây là bản backup). Không truyền gì ⇒ kỳ mặc định của {@code PayrollPeriodQuery.reportScope} (OPEN mới nhất,
 * rồi LOCKED/CLOSED mới nhất); workspace chưa có kỳ nào, hoặc {@code periodId=all} ⇒ toàn bộ task của workspace. Tên workspace
 * không còn được đọc ra tháng (1359 không còn trả). {@code month} (YYYY-MM, luật tháng cũ: deadline → createdAt → toàn bộ)
 * còn nhận MỘT bản phát hành cho ai đang gọi nó — web chưa gọi route này; bỏ ở lượt D.
 */
public interface MonthlyTaskExportService {

    /** {@code fileName} đã sạch ký tự cấm (D-BG-12); {@code bytes} là file .xlsx hoàn chỉnh. */
    record ExportFile(String fileName, byte[] bytes) {
    }

    /**
     * @param periodId round B: the payroll period to export; null/blank = the default period; {@code "all"} = every task of
     *                 the workspace; another workspace's / unknown ⇒ 404 / 1603
     * @param month    deprecated (one release): the legacy month filter instead of a period; never together with
     *                 {@code periodId} (400)
     */
    ExportFile exportMonthlyTasks(String userId, String workspaceId, String periodId, YearMonth month);
}
