package xyz.hustlytasker.notification.service;

import xyz.hustlytasker.notification.dto.request.UpdateNotificationPreferenceRequest;
import xyz.hustlytasker.notification.dto.response.NotificationListResponse;
import xyz.hustlytasker.notification.dto.response.NotificationPreferenceResponse;
import xyz.hustlytasker.notification.dto.response.NotificationResponse;
import xyz.hustlytasker.notification.dto.response.NotificationUnsubscribePreviewResponse;
import xyz.hustlytasker.notification.entity.Notification;

import java.util.List;

/**
 * F12 — {@code NotificationActions} của class diagram, nửa TRONG PHẠM VI (§2).
 *
 * <p>Ngoài phạm vi và là khoảng trống CÓ TÊN, không phải thiếu sót: {@code PushActions.*} (D3, web push),
 * và nửa "broadcast" của {@code createAndBroadcastNotifications} (D2, realtime tới chuông — chuông vẫn cập
 * nhật qua vòng poll 30 giây msg#29 mà diagram tự vẽ độc lập với đường realtime).
 *
 * <p><b>Mọi method nhận {@code userId} của người gọi làm tham số ĐẦU TIÊN và lọc theo nó.</b>
 * {@code Notification} không có {@code workspaceId} — ranh giới cô lập duy nhất của bảng này là chủ nhân
 * dòng dữ liệu, nên không có {@code WorkspaceAccessService} nào gác hộ ở đây như các module khác.
 */
public interface NotificationActionsService {

    // ==================================================== Nửa nội bộ (msg#7-9)

    /**
     * {@code createNotificationInternal(params)} — lưu một dòng RỒI đưa qua cổng email
     * ({@link NotificationEmailGate#maybeSend(Notification)}, mẫu thư chung).
     *
     * <p>Dùng bởi {@code TaskDeadlineScheduler} (hai loại hạn chót). 20 call site
     * {@code notificationRepository.save(...)} có sẵn từ F03-F11 KHÔNG được đổi sang đây trong phạm vi
     * đã chốt: 15 trong số đó hôm nay không gửi email nào, và định tuyến chúng qua đây sẽ bắt đầu gửi
     * thư mà người dùng hiện không nhận — mở rộng phạm vi sản phẩm chứ không phải retrofit. 5 chỗ còn
     * lại giữ mẫu thư riêng và chỉ thêm cổng gác, xem {@link NotificationEmailGate}.
     */
    Notification createInternal(CreateNotificationParams params);

    /**
     * {@code createBulkNotificationsInternal(userIds, params)} — cùng nội dung, N người nhận, một
     * {@code saveAll}, rồi từng dòng đi qua cổng email riêng (preference là của TỪNG người).
     *
     * <p><b>Chưa có consumer trong pha này.</b> Build vì class diagram vẽ nó như anh em sinh đôi của bản
     * số ít, cùng lý lẽ {@code Notification.metadata} được map dù chưa ai đọc. Hai chỗ fan-out đang có
     * ({@code TaskAdminNotifier}, {@code ProfileAdminNotifier}) vẫn dùng {@code saveAll} thẳng — chuyển
     * chúng sang đây sẽ bắt đầu gửi email cho admin, đúng cái nằm ngoài phạm vi đã chốt ở trên.
     */
    List<Notification> createBulkInternal(List<String> userIds, CreateNotificationParams params);

    // ==================================================== Cụm 2 — chuông (msg#29-42)

    /** msg#34-37. {@code cursor} null = trang đầu; {@code nextCursor} null trong response = hết trang. */
    NotificationListResponse getNotifications(String userId, String cursor, int limit, boolean unreadOnly,
                                             boolean archivedOnly);

    /** msg#30-32 — con số trên chuông. Không tính dòng đã lưu trữ. */
    long getUnreadCount(String userId);

    /** IDOR: id của người khác trả 404 {@code NOTIFICATION_NOT_FOUND} y hệt id không tồn tại. */
    NotificationResponse markRead(String userId, String notificationId);

    /** msg#39-41. Trả số dòng thật sự đổi. */
    int markAllRead(String userId);

    /** State diagram §4: lưu trữ đặt LUÔN {@code isRead = true}, kể cả khi dòng đó đang chưa đọc. */
    NotificationResponse archive(String userId, String notificationId);

    /** {@code clearAllArchived} — XOÁ CỨNG, ngoại lệ có chủ đích của dự án. Trả số dòng đã xoá. */
    int clearAllArchived(String userId);

    // ==================================================== Cụm 3 — preference (msg#43-47)

    /** Chưa có dòng nào = trả default của schema, KHÔNG phải 404. Xem {@code NotificationPreference}. */
    NotificationPreferenceResponse getPreferences(String userId);

    NotificationPreferenceResponse updatePreferences(String userId, UpdateNotificationPreferenceRequest request);

    // ==================================================== Cụm 4 — huỷ đăng ký (msg#69-72)

    /** GET công khai — CHỈ xem trước, không đổi gì. Xem javadoc {@code NotificationController}. */
    NotificationUnsubscribePreviewResponse previewUnsubscribe(String token);

    /** POST công khai — huỷ thật ({@code emailEnabled = false}). Bấm lại lần nữa vẫn 200, không phải lỗi. */
    NotificationPreferenceResponse unsubscribeByToken(String token);
}
