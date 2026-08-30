package xyz.hustlytasker.notification.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;

/**
 * F12 msg#34-37 — mã hoá/giải mã con trỏ phân trang keyset của danh sách chuông.
 *
 * <p><b>Con trỏ phải mang CẢ {@code createdAt} lẫn {@code id}</b>, đúng cặp mà bốn finder của
 * {@code NotificationRepository} sắp xếp theo. {@code createdAt} một mình không duy nhất — một hành
 * động fan-out cho N người tạo N dòng trong cùng một mili-giây — và Giai đoạn B đã chứng minh điều đó
 * không phải lý thuyết: {@code AuditingEntityListener} ghi đè {@code createdAt} lúc INSERT nên dữ liệu
 * dựng bằng setter cho ra nhiều dòng CÙNG một mốc, và cả trang rơi về vế {@code id}.
 *
 * <p><b>Base64URL của {@code createdAt|id}, không phải JSON và cũng không phải offset.</b> Chuỗi đục để
 * client không tự dựng con trỏ (rồi phụ thuộc vào định dạng nội bộ này), nhưng KHÔNG mã hoá — nó không
 * chứa bí mật gì, chỉ chứa đúng những giá trị mà chính response đã trả ra.
 *
 * <p><b>Con trỏ hỏng là 400, không phải "im lặng quay về trang đầu".</b> Một client gửi con trỏ rác mà
 * được trả trang đầu sẽ lặp vô hạn qua cùng 20 dòng đó và không ai biết vì sao. Mã lỗi
 * {@link ErrorCode#NOTIFICATION_CURSOR_INVALID} vì thế được mint ở Giai đoạn C — khác hai mã mà Giai
 * đoạn B CỐ Ý không mint (B-2): con trỏ là tham số query tự do, bean validation không chặn nó, nên đây
 * là một nhánh thật sự ném được.
 */
public final class NotificationCursor {

    private NotificationCursor() {
    }

    private static final String SEPARATOR = "|";

    public record Position(LocalDateTime createdAt, String id) {
    }

    /** Con trỏ trỏ tới dòng CUỐI của trang vừa trả — trang sau bắt đầu ngay sau nó. */
    public static String encode(Notification last) {
        String raw = last.getCreatedAt().toString() + SEPARATOR + last.getId();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static Position decode(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int separator = raw.lastIndexOf(SEPARATOR);
            if (separator <= 0 || separator == raw.length() - 1) {
                throw new AppException(ErrorCode.NOTIFICATION_CURSOR_INVALID);
            }
            // lastIndexOf chứ không phải indexOf: LocalDateTime.toString() không chứa '|', nhưng id là
            // text tự do trong schema (không ràng buộc UUID) nên tách từ phải sang trái là an toàn hơn.
            return new Position(
                    LocalDateTime.parse(raw.substring(0, separator)),
                    raw.substring(separator + 1));
        } catch (AppException e) {
            throw e;
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new AppException(ErrorCode.NOTIFICATION_CURSOR_INVALID);
        }
    }
}
