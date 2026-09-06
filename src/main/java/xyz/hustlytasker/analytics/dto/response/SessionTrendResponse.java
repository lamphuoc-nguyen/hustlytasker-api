package xyz.hustlytasker.analytics.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * P4 {@code F5} — một cột của biểu đồ phiên truy cập ({@code getSessionTrends}).
 *
 * <p>Đúng hình dạng hệ cũ trả: {@code { time, sessions }}, đúng 24 phần tử, nhãn {@code "HH:00"}.
 *
 * <h2>Vì sao giữ nhãn chuỗi thay vì trả mốc thời gian</h2>
 * Khác {@code LivePresenceResponse.lastHeartbeat} (ở đó chuỗi đã định dạng là <b>dữ liệu bị mất
 * mát</b> và client phải parse ngược). Ở đây {@code time} không phải một mốc thời gian bị định dạng
 * — nó là <b>nhãn của một nhóm</b>, và cái nhóm đó mới là dữ liệu. Trả mốc thời gian sẽ ngụ ý một độ
 * chính xác không có: mọi phiên trong khoảng 60 phút đều rơi vào cùng một cột.
 *
 * <p>⚠️ Nhãn tính theo <b>giờ địa phương của tiến trình</b>, đúng như hệ cũ ({@code getHours()} của
 * JS chạy theo giờ máy chủ). Prod chạy {@code TZ: UTC} nên nhãn là giờ UTC.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SessionTrendResponse {

    /** {@code "HH:00"} — giờ bắt đầu của cột. */
    private String time;

    /** Số phiên bắt đầu trong giờ đó. Luôn có mặt, kể cả khi bằng 0 (hệ cũ khởi tạo đủ 24 ô). */
    private int sessions;
}
