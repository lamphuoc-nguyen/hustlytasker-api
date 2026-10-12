package xyz.hustlytasker.notification.service;

import xyz.hustlytasker.notification.entity.NotificationType;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * F12 — {@code NotificationEmailLib.-BYPASS_CONFIG}, bảng "loại thông báo nào được phép vượt qua cách
 * GOM thư của người dùng".
 *
 * <p>Bảng này tồn tại vì hai guard của sequence KHÔNG phải điều kiện trần: chúng đọc là
 * {@code [digest HOURLY/DAILY và không bypassDigest]} (msg#12) và
 * {@code [đang quiet hours và không bypassQuietHours]} (msg#13). Checklist §2 ghi rõ đây là một quyết
 * định SẢN PHẨM, và "bảng rỗng" cũng là một lựa chọn chứ không phải mặc định — nên nó được hỏi chứ
 * không đoán.
 *
 * <p><b>Quyết định của user, 2026-08-30: hai loại hạn chót vượt qua CẢ HAI cửa.</b>
 * {@link NotificationType#TASK_OVERDUE} và {@link NotificationType#TASK_DEADLINE_APPROACHING} là hai
 * loại duy nhất mà giá trị của lá thư nằm ở chỗ nó tới ĐÚNG LÚC: một cảnh báo "sắp tới hạn" đọc được
 * sau khi đã quá hạn thì không còn là cảnh báo. Mọi loại còn lại (giao task, đổi trạng thái, mời
 * workspace, bình luận, quyết định của khách…) đi theo đúng preference. Status automation v2 W2 (2026-10-04) thêm loại
 * thứ ba cùng lý do: {@link NotificationType#TASK_DEADLINE_IMMINENT}, nhắc 1 giờ trước hạn.
 *
 * <p><b>Cái bảng này KHÔNG vượt qua được:</b> {@code emailEnabled = false} và
 * {@code emailDigestMode = OFF}. Đó là msg#11, một nhánh {@code alt} riêng đứng TRƯỚC hai nhánh có
 * bypass, và diagram không vẽ cờ bypass nào cho nó. Người bấm link huỷ nhận email ở msg#71 phải im
 * lặng tuyệt đối — một "ngoại lệ khẩn cấp" xuyên qua lời từ chối đó là chính xác thứ khiến người ta
 * bấm nút báo spam thay vì bấm huỷ lần nữa.
 *
 * <p>Thêm loại mới vào đây là đổi HÀNH VI GỬI THƯ của sản phẩm, không phải một dòng cấu hình —
 * giữ danh sách ngắn và có lý do viết kèm.
 */
public final class NotificationBypassConfig {

    private NotificationBypassConfig() {
    }

    /** Hai cờ của một loại. {@code false/false} là mặc định cho mọi loại không có trong bảng. */
    public record Bypass(boolean digest, boolean quietHours) {
        static final Bypass NONE = new Bypass(false, false);
        static final Bypass BOTH = new Bypass(true, true);
    }

    private static final Map<NotificationType, Bypass> TABLE = new EnumMap<>(NotificationType.class);

    static {
        // F17 D9 (2026-09-09): hai loại thanh toán vượt CẢ HAI — "thẻ của bạn bị từ chối" bị giữ tới 8h sáng hay
        // gộp vào digest cuối ngày là đúng loại lỗi "một quy tắc áp ở đường này, hở ở đường kia".
        // Status automation v2 W2 (2026-10-04): the 1h reminder (TASK_DEADLINE_IMMINENT) joins the two deadline types — same
        // reason, even more so: a "1 hour left" email held until 8am or folded into a digest is no reminder at all.
        for (NotificationType type : Set.of(NotificationType.TASK_OVERDUE,
                NotificationType.TASK_DEADLINE_APPROACHING, NotificationType.TASK_DEADLINE_IMMINENT,
                NotificationType.BILLING_TRIAL_ENDING, NotificationType.BILLING_PAYMENT_FAILED)) {
            TABLE.put(type, Bypass.BOTH);
        }
    }

    /**
     * F17 D9 (2026-09-09): loại nào gửi email KHÔNG kèm link huỷ đăng ký. Một thư "thẻ của bạn bị từ chối" mà
     * huỷ đăng ký được là một ca hỗ trợ, không phải một tính năng. Tách khỏi {@link Bypass} để không đổi hình
     * dạng record mà 5 call site đang dùng.
     */
    private static final Set<NotificationType> NO_UNSUBSCRIBE_LINK = Set.of(
            NotificationType.BILLING_TRIAL_ENDING, NotificationType.BILLING_PAYMENT_FAILED);

    public static boolean omitsUnsubscribeLink(NotificationType type) {
        return type != null && NO_UNSUBSCRIBE_LINK.contains(type);
    }

    public static Bypass of(NotificationType type) {
        return type == null ? Bypass.NONE : TABLE.getOrDefault(type, Bypass.NONE);
    }
}
