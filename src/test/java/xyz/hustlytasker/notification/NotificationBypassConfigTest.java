package xyz.hustlytasker.notification;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.NotificationBypassConfig;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F12 Giai đoạn D — bảng {@code BYPASS_CONFIG} (quyết định C-D2 của user, 2026-08-30).
 *
 * <p>Thứ file này bảo vệ không phải là "hai loại hạn chót vượt được cửa" — đó là phần dễ nhớ. Nó bảo vệ
 * vế CÒN LẠI: <b>đúng hai loại đó và không loại nào khác.</b> Thêm một loại vào bảng là đổi HÀNH VI GỬI
 * THƯ của sản phẩm (một loại có bypass sẽ xuyên qua cả chế độ digest lẫn giờ im lặng người dùng tự đặt),
 * và một thay đổi cỡ đó không được đi qua dưới dạng một dòng thêm vào map mà không ai thấy.
 */
class NotificationBypassConfigTest {

    /**
     * Đúng những gì user chốt ở C-D2. Đổi hằng số này là đổi hành vi sản phẩm, không phải sửa test.
     *
     * <p><b>Đổi lần 1 — F17 D9 (chủ dự án chốt 2026-09-02, code 2026-09-09):</b> hai thông báo tiền nong
     * {@code BILLING_TRIAL_ENDING} ("sắp hết thử — 14 ngày nữa là chỉ-đọc") và {@code BILLING_PAYMENT_FAILED}
     * ("Paddle thu tiền hỏng, đang thử lại") vượt cả digest lẫn giờ im lặng: đây là hai thông báo DUY NHẤT của
     * cả vòng đời thuê bao (D9 "im lặng, chỉ báo khi thu tiền hỏng và khi thử sắp hết"), và một cái bị gom vào
     * digest sáng hôm sau có thể tới sau khi khách đã bị khoá ghi. Giai đoạn D thêm vào bảng nhưng quên dòng này —
     * full suite Giai đoạn G bắt được, đúng việc test này sinh ra để làm.
     *
     * <p><b>Đổi lần 2 — status automation v2 W2 (2026-10-04):</b> nhắc 1 giờ trước hạn có loại riêng
     * {@code TASK_DEADLINE_IMMINENT} (spec v2 §9.6, AC25) và đi cùng hai loại hạn chót: chủ dự án giữ email cho thông báo hạn
     * chót, vượt digest và giờ im lặng như hôm nay.
     */
    private static final Set<NotificationType> EXPECTED_BYPASS = EnumSet.of(
            NotificationType.TASK_OVERDUE,
            NotificationType.TASK_DEADLINE_APPROACHING,
            NotificationType.TASK_DEADLINE_IMMINENT,
            NotificationType.BILLING_TRIAL_ENDING,
            NotificationType.BILLING_PAYMENT_FAILED);

    @Test
    void exactlyTheTwoDeadlineTypesBypassBothGates() {
        for (NotificationType type : NotificationType.values()) {
            NotificationBypassConfig.Bypass bypass = NotificationBypassConfig.of(type);
            if (EXPECTED_BYPASS.contains(type)) {
                assertTrue(bypass.digest(), type + " phải vượt được chế độ digest");
                assertTrue(bypass.quietHours(), type + " phải vượt được giờ im lặng");
            } else {
                assertFalse(bypass.digest(),
                        type + " KHÔNG được vượt chế độ digest — thêm loại vào BYPASS_CONFIG là đổi hành "
                                + "vi gửi thư của sản phẩm, xem C-D2");
                assertFalse(bypass.quietHours(),
                        type + " KHÔNG được vượt giờ im lặng — xem C-D2");
            }
        }
    }

    /**
     * {@code type == null} không nên xảy ra ({@code Notification.type} là {@code NOT NULL}), nhưng cổng
     * email tra bảng này TRƯỚC mọi thứ khác, nên nó phải trả lời được thay vì ném — hỏng an toàn theo
     * chiều "không bypass" chứ không phải chiều "vượt hết".
     */
    @Test
    void anUnknownTypeDefaultsToNoBypass() {
        NotificationBypassConfig.Bypass bypass = NotificationBypassConfig.of(null);
        assertFalse(bypass.digest());
        assertFalse(bypass.quietHours());
    }
}
