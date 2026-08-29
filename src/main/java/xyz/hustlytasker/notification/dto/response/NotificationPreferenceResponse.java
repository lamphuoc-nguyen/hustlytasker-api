package xyz.hustlytasker.notification.dto.response;

import lombok.Builder;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.NotificationPreference;

/**
 * F12 — {@code getMyNotificationPreferences}.
 *
 * <p><b>{@link #defaults()} tồn tại vì "chưa có dòng preference" KHÔNG phải là lỗi.</b> Đại đa số user chưa
 * từng mở trang cài đặt, và lúc đó giá trị đang có hiệu lực chính là default của schema
 * ({@code emailEnabled = true}, {@code REALTIME}, không giờ im lặng) — trả 404 hay trả rỗng ở đây sẽ khiến UI
 * phải tự đoán mặc định, và đoán sai một lần là hiển thị "email đang tắt" cho một người vẫn đang nhận email.
 * Giữ mặc định ở đúng một chỗ, cạnh entity định nghĩa nó.
 */
@Builder
public record NotificationPreferenceResponse(
        boolean emailEnabled,
        String emailDigestMode,
        Integer quietHoursStart,
        Integer quietHoursEnd
) {
    public static NotificationPreferenceResponse fromEntity(NotificationPreference p) {
        return NotificationPreferenceResponse.builder()
                .emailEnabled(p.isEmailEnabled())
                .emailDigestMode(p.getEmailDigestMode())
                .quietHoursStart(p.getQuietHoursStart())
                .quietHoursEnd(p.getQuietHoursEnd())
                .build();
    }

    /** Giá trị đang có hiệu lực cho một user chưa có dòng {@code NotificationPreference} nào. */
    public static NotificationPreferenceResponse defaults() {
        return NotificationPreferenceResponse.builder()
                .emailEnabled(true)
                .emailDigestMode(EmailDigestMode.REALTIME)
                .quietHoursStart(null)
                .quietHoursEnd(null)
                .build();
    }
}
