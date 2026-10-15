package xyz.hustlytasker.analytics.service;

import xyz.hustlytasker.analytics.dto.response.AnalyticsEntryResponse;
import xyz.hustlytasker.analytics.dto.response.UserPerformanceResponse;

import java.util.List;

/**
 * P4 Giai đoạn D + E — cụm {@code AnalyticsActions} của class diagram: phần TỔNG HỢP ở D (msg#14–22), phần theo TỪNG NHÂN SỰ ở
 * E (msg#31).
 *
 * <p><b>Round A2 (owner Q3, 2026-10-12):</b> điểm phạt / sổ ghi lỗi đã gỡ khỏi hệ thống — {@code getUserErrorDetails},
 * {@code removeErrorLog} và {@code getStaffErrorLogsDetail} không còn, và hai hành động còn lại chỉ đếm task hoàn tất.
 *
 * <h2>⚠️ KHÔNG method nào ở đây được nuốt lỗi thành mảng rỗng ({@code D4})</h2>
 * Cả ba server action của hệ cũ bọc thân hàm trong {@code try { ... } catch(e) { return [] }}. Bản
 * port <b>cố ý lệch diagram và lệch hệ cũ</b> ở điểm này: một endpoint phân tích trả mảng rỗng khi
 * DB hỏng là <i>nói dối bằng dữ liệu</i>. Nó còn nuốt cả lỗi phân quyền: ở hệ cũ, một người không đủ
 * quyền và một workspace sạch trơn cho ra CÙNG một response.
 */
public interface AnalyticsService {

    /**
     * {@code D3}/{@code D5} — bảng phân tích hiệu suất của cả workspace: mỗi người có ít nhất một task hoàn tất, với số task đó.
     *
     * <p><b>Guard {@code ADMIN}</b> (msg#15/#18) — khác hẳn bảng vàng của Giai đoạn C, nơi guard là
     * {@code MEMBER}. Hai cụm trong CÙNG một diagram có hai mức quyền khác nhau, và đó là hệ cũ:
     * {@code Leaderboard.tsx} hiện ở cả dashboard/admin/editor, còn {@code AnalyticsTable} chỉ sống
     * dưới {@code /admin/analytics} và {@code /mc/analytics}.
     *
     * <p><b>Round B (plan §4.6):</b> counts the tasks of ONE payroll period — {@code periodId}, or the default
     * ({@code PayrollPeriodQuery.reportScope}: newest OPEN, else newest LOCKED/CLOSED, else the whole workspace);
     * {@code "all"} = the whole workspace. A period of another workspace / unknown id ⇒ 404 / 1603, after the access check.
     */
    default List<AnalyticsEntryResponse> getAnalyticsData(String callerUserId, String workspaceId, String periodId) {
        return getAnalyticsData(callerUserId, workspaceId, periodId, null, null);
    }

    /**
     * Video review R2 (SPEC.md §3.2, D6 — the Workload view): guarded by the caller's VIEW_WORKLOAD, not ADMIN; the rows are
     * that scope ∩ the project ({@code clientId}, a brand with its sub-projects) / subfolder ({@code projectFolderId}) being
     * viewed, filtered in SQL. OWN = only the caller's own row. OFF, or a location outside the grant ⇒ 1615.
     */
    List<AnalyticsEntryResponse> getAnalyticsData(String callerUserId, String workspaceId, String periodId,
                                                  Integer clientId, String projectFolderId);

    /**
     * {@code E1}/{@code E3} — con số đầu trang hồ sơ nhân sự: số task hoàn tất.
     *
     * <p>Guard <b>ADMIN của workspace HOẶC chính người đó</b>, hai nhánh tách rời ({@code E2}); lý lẽ vì sao bản port CÓ nhánh
     * admin trong khi hệ cũ đang chạy thì không: {@code P4-18}.
     *
     * <p>⚠️ Hệ cũ bọc thân hàm trong {@code catch} rồi trả số 0 — <b>tệ hơn cả mảng rỗng của {@code D4}</b>: một người có 40 task
     * hiện thành "0", một con số SAI trông hoàn toàn hợp lệ. Bản port để lỗi đi ra thật.
     *
     * <p><b>Round B:</b> same period rule as {@link #getAnalyticsData}; the response names the period it counted.
     */
    UserPerformanceResponse getUserPerformanceScore(String callerUserId, String workspaceId, String targetUserId,
                                                    String periodId);
}
