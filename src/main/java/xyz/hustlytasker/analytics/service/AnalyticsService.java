package xyz.hustlytasker.analytics.service;

import xyz.hustlytasker.analytics.dto.response.AnalyticsEntryResponse;
import xyz.hustlytasker.analytics.dto.response.StaffErrorTaskResponse;
import xyz.hustlytasker.analytics.dto.response.UserErrorDetailResponse;
import xyz.hustlytasker.analytics.dto.response.UserPerformanceResponse;

import java.util.List;

/**
 * P4 Giai đoạn D + E — trọn cụm {@code AnalyticsActions} của class diagram (5 hành động): phần TỔNG
 * HỢP ở D (msg#14–22), phần theo TỪNG NHÂN SỰ ở E (msg#31).
 *
 * <h2>⚠️ KHÔNG method nào ở đây được nuốt lỗi thành mảng rỗng ({@code D4})</h2>
 * Cả ba server action của hệ cũ bọc thân hàm trong {@code try { ... } catch(e) { return [] }}. Bản
 * port <b>cố ý lệch diagram và lệch hệ cũ</b> ở điểm này: một endpoint phân tích trả mảng rỗng khi
 * DB hỏng là <i>nói dối bằng dữ liệu</i> — admin đọc được "không ai có lỗi nào" thay vì "hệ thống
 * đang hỏng", và đó không phải "hành vi người dùng" mà §1.1 bảo vệ. Nó còn nuốt cả lỗi phân quyền:
 * ở hệ cũ, một người không đủ quyền và một workspace sạch trơn cho ra CÙNG một response.
 */
public interface AnalyticsService {

    /**
     * {@code D3}/{@code D5} — bảng phân tích hiệu suất của cả workspace.
     *
     * <p><b>Guard {@code ADMIN}</b> (msg#15/#18) — khác hẳn bảng vàng của Giai đoạn C, nơi guard là
     * {@code MEMBER}. Hai cụm trong CÙNG một diagram có hai mức quyền khác nhau, và đó là hệ cũ:
     * {@code Leaderboard.tsx} hiện ở cả dashboard/admin/editor, còn {@code AnalyticsTable} chỉ sống
     * dưới {@code /admin/analytics} và {@code /mc/analytics}.
     */
    List<AnalyticsEntryResponse> getAnalyticsData(String callerUserId, String workspaceId);

    /**
     * {@code D2b} — bung một hàng trong bảng trên: toàn bộ từ điển mã lỗi còn hiệu lực, kèm số lần
     * vi phạm và điểm phạt của MỘT người trong workspace này.
     *
     * <p><b>Guard hai nhánh: ADMIN của workspace HOẶC chính người đó</b> (msg#31) — không gộp thành
     * một. ⚠️ Bản đang chạy của hệ cũ thực tế chỉ cho CHÍNH NGƯỜI ĐÓ xem, vì nhánh admin của nó đi
     * qua cờ {@code isGlobalAdmin} vốn được hard-code {@code false} từ Sprint Z; admin bung một hàng
     * người khác chỉ thấy panel trắng. Đó là một khiếm khuyết mà chính hệ cũ đã ghi lại kèm cách sửa
     * (<i>"Fix = gate theo workspaceRole ∈ {OWNER, ADMIN}"</i>), không phải một lựa chọn sản phẩm —
     * xem {@code P4-18}. Bản port làm theo diagram + ghi chú đó.
     */
    List<UserErrorDetailResponse> getUserErrorDetails(String callerUserId, String workspaceId, String targetUserId);

    /**
     * {@code D6} — gỡ MỘT dòng sổ ghi lỗi. <b>Xoá CỨNG</b>, không soft-delete (bảng không có cột nào
     * để đánh dấu), nên lời gọi audit trong impl để TRẦN theo luật P7 F1 vế (a).
     *
     * <p><b>Guard {@code ADMIN}.</b> ⚠️ Hệ cũ kiểm hai lớp — {@code verifyWorkspaceAccess(ADMIN)} rồi
     * {@code workspaceRole !== 'ADMIN'} — và lớp thứ hai <b>loại nhầm OWNER</b>: một profile OWNER
     * qua được cổng thứ nhất (OWNER ≥ ADMIN) rồi bị cổng thứ hai chặn vì role của họ không đúng chuỗi
     * {@code 'ADMIN'}. Bản port dùng một cổng {@code isAtLeast(ADMIN)}, tức OWNER gỡ được — cùng gốc
     * và cùng cách sửa với {@code P4-18}, ghi ở {@code P4-19}.
     */
    void removeErrorLog(String callerUserId, String workspaceId, String errorLogId);

    /**
     * {@code E1}/{@code E3} — hai con số đầu trang hồ sơ nhân sự: số task hoàn tất + tổng điểm phạt.
     *
     * <p>Guard giống hệt {@link #getUserErrorDetails} — <b>ADMIN của workspace HOẶC chính người
     * đó</b>, hai nhánh tách rời ({@code E2}). Ba hàm của cụm drill-down dùng chung đúng luật này;
     * lý lẽ vì sao bản port CÓ nhánh admin trong khi hệ cũ đang chạy thì không: {@code P4-18}.
     *
     * <p>⚠️ Hệ cũ bọc thân hàm trong {@code catch} rồi trả {@code { taskCount: 0, totalPenalty: 0 }}
     * — <b>tệ hơn cả mảng rỗng của {@code D4}</b>: một người có 40 task và 12 điểm phạt hiện thành
     * "0 và 0", tức một con số SAI trông hoàn toàn hợp lệ, không phải một danh sách trống mà người
     * đọc còn nghi ngờ được. Bản port để lỗi đi ra thật.
     */
    UserPerformanceResponse getUserPerformanceScore(String callerUserId, String workspaceId, String targetUserId);

    /**
     * {@code E1} — màn "Hồ sơ vi phạm": mọi dòng lỗi của một người, <b>nhóm theo task</b>, task có
     * lỗi mới nhất đứng đầu.
     *
     * <p>Guard hai nhánh, y như {@link #getUserPerformanceScore}.
     *
     * <p>Khác {@link #getUserErrorDetails} (Giai đoạn D) ở CÁCH CẮT dữ liệu, không phải ở nguồn: D
     * nhóm theo <b>mã lỗi</b> và trả cả từ điển (kể cả mã chưa vi phạm); E nhóm theo <b>task</b> và
     * chỉ trả những gì đã xảy ra. Hệ cũ có cả hai màn hình và người dùng đọc cả hai.
     */
    List<StaffErrorTaskResponse> getStaffErrorLogsDetail(String callerUserId, String workspaceId,
                                                          String targetUserId);
}
