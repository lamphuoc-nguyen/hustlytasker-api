package xyz.hustlytasker.analytics.service;

import xyz.hustlytasker.analytics.dto.request.TrackEventsRequest;
import xyz.hustlytasker.analytics.dto.response.EventLogResponse;
import xyz.hustlytasker.analytics.dto.response.SessionTrendResponse;

import java.util.List;

/**
 * P4 Giai đoạn F — cụm {@code TrackingActions} còn lại sau khi B đã lấy phần hiện diện.
 *
 * <h2>Ba đường ĐỌC ở đây scope theo PROFILE, không theo workspace</h2>
 * Khác hẳn {@code AnalyticsService} (Giai đoạn D/E), nơi mọi endpoint mang {@code workspaceId} trên
 * đường dẫn và gate {@code verifyAccess(ADMIN)}. Đây không phải một sự thiếu nhất quán mà là hai cụm
 * khác nhau trong CÙNG một diagram: hệ cũ lấy {@code sessionProfileId} từ phiên cho cả bốn hành động
 * tracking ({@code getLivePresence} của B cộng ba hành động ở đây) và <b>không</b> nhận tham số tenant
 * nào. Hệ quả trực tiếp: <b>không có tham số nào để trỏ sang tenant khác</b> — cùng lá chắn mà
 * {@code PresenceController} đã dựng.
 *
 * <h2>Cả ba trả DANH SÁCH RỖNG, không phải lỗi, ở hai cổng</h2>
 * Chưa chọn profile, hoặc người gọi là {@code CLIENT} ({@code AUDIT HT-034}). Đó là <b>hành vi
 * guard</b>, khác hẳn {@code catch} nuốt lỗi DB ở msg#19 mà {@code D4} cấm port: lỗi DB ở đây vẫn nổi
 * lên thành lỗi thật, vì "không có dữ liệu" và "hệ thống hỏng" không được phép trông giống nhau.
 */
public interface TrackingService {

    /**
     * {@code F1} — ghi một LÔ sự kiện ({@code Q-P4-3} = (a)).
     *
     * @param userId  người gọi, từ {@code SecurityContext}; luôn được ghi vào {@code Event.userId}
     * @param request phiên + tối đa 50 sự kiện
     * @return số sự kiện đã ghi
     */
    int trackEvents(String userId, TrackEventsRequest request);

    /**
     * {@code F5} — 24 cột số phiên theo giờ, cửa sổ 24 giờ gần nhất.
     *
     * @return đúng 24 phần tử khi có quyền đọc; <b>danh sách rỗng</b> nếu chưa chọn profile hoặc
     *         người gọi là {@code CLIENT}
     */
    List<SessionTrendResponse> getSessionTrends(String callerUserId, String activeProfileId);

    /**
     * {@code F5} — N sự kiện gần nhất của profile đang chọn, mới nhất lên đầu.
     *
     * @param limit số hàng tối đa; kẹp về khoảng hợp lệ ở tầng service
     */
    List<EventLogResponse> getRecentEventLogs(String callerUserId, String activeProfileId, int limit);

    /**
     * {@code F5} — ma trận nhiệt 7×24 (thứ × giờ) của 7 ngày gần nhất, có trọng số theo loại sự kiện.
     *
     * @return 7 hàng × 24 cột, hàng 0 là <b>Chủ nhật</b> ({@code Date.getDay()} của JS); danh sách
     *         rỗng nếu không có quyền đọc
     */
    List<List<Integer>> getFrictionData(String callerUserId, String activeProfileId);
}
