package xyz.hustlytasker.notification.dto.response;

import lombok.Builder;

import java.util.List;

/**
 * F12 msg#37 — đúng ba thứ diagram vẽ trong response của {@code getNotifications}: danh sách, con trỏ trang
 * sau, và số chưa đọc.
 *
 * <p><b>{@code nextCursor} là chuỗi đục, không phải offset.</b> Repository phân trang theo keyset
 * ({@code createdAt}+{@code id}, xem {@code NotificationRepository}), nên con trỏ phải mã hoá đúng cặp đó.
 * Phần mã hoá/giải mã thuộc Giai đoạn C (tầng service) — DTO này chỉ mang chuỗi. {@code null} = hết trang.
 *
 * <p><b>{@code unreadCount} đi kèm ngay trong response danh sách</b> chứ không bắt client gọi thêm
 * {@code /unread-count}: diagram vẽ msg#36-37 trả cả hai trong một lượt, và chuông cần cập nhật con số ngay
 * lúc mở panel.
 */
@Builder
public record NotificationListResponse(
        List<NotificationResponse> items,
        String nextCursor,
        long unreadCount
) {
}
