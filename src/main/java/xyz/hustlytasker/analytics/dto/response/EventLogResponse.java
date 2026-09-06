package xyz.hustlytasker.analytics.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.analytics.repository.EventLogProjection;
import xyz.hustlytasker.analytics.util.UserDisplayName;

import java.time.LocalDateTime;

/**
 * P4 {@code F5} — một hàng của bảng nhật ký sự kiện ({@code getRecentEventLogs}).
 *
 * <h2>⚠️ Tên hiển thị ở đây là luật thứ TƯ của P4, và bậc dự phòng là {@code "Guest"}</h2>
 * Hệ cũ: {@code l.user?.nickname || l.user?.username || 'Guest'}. Ba luật kia:
 * bảng vàng/bảng phân tích dùng {@code displayName → nickname → username}; bảng "đang online" dùng
 * {@code nickname → username → "Unknown"}; dòng "Ghi nhận bởi" dùng
 * {@code nickname → username → "Hệ thống"}. Xem bảng đầy đủ ở {@code UserDisplayName} và
 * {@code P4-17}/{@code P4-30}.
 *
 * <p>Bậc dự phòng ở đây <b>không phải chuyện lý thuyết</b>: {@code Event.userId} nullable, và trên
 * Neon <b>cả 14 hàng hiện có đều {@code NULL}</b> (hệ cũ ghi sự kiện không cần đăng nhập). Nghĩa là
 * {@code "Guest"} là giá trị mà 100% dữ liệu lịch sử sẽ hiện ra — đây là bậc duy nhất trong bốn luật
 * thật sự chạy thường xuyên. Đường ghi của bản port luôn điền {@code userId}, nên hàng mới không rơi
 * vào bậc này.
 *
 * <h2>Không có {@code metadata}</h2>
 * Hệ cũ cũng không trả. Đó là lá chắn chính của {@code H3}: {@code Event.metadata} do client khai tự
 * do, và cách chắc chắn nhất để nó không rò ra là <b>không có đường đọc nào</b>.
 */
@Data
@Builder
public class EventLogResponse {

    private String id;

    /** Thời điểm sự kiện. Client tự định dạng — hệ cũ trả {@code toLocaleTimeString('vi-VN')}. */
    private LocalDateTime createdAt;

    /** Tên hiển thị đã áp luật {@code nickname → username → "Guest"}. */
    private String user;

    private String avatarUrl;

    /** {@code eventType} thô — {@code PAGE_VIEW}/{@code BUTTON_CLICK}/… */
    private String event;

    /** {@code featureName} thô — hệ cũ ghi đường dẫn trang. */
    private String feature;

    public static EventLogResponse fromProjection(EventLogProjection p) {
        return EventLogResponse.builder()
                .id(p.getId())
                .createdAt(p.getCreatedAt())
                .user(UserDisplayName.nicknameFirstOrGuest(p.getNickname(), p.getUsername()))
                .avatarUrl(p.getAvatarUrl())
                .event(p.getEventType())
                .feature(p.getFeatureName())
                .build();
    }
}
