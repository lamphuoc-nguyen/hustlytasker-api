package xyz.hustlytasker.review.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;

/**
 * P6 E3 — con trỏ keyset của {@code listTrash}. Cùng khuôn {@code NotificationCursor} (F12 msg#34-37),
 * copy có chủ đích chứ không tái dùng: hai module không được import util của nhau
 * ({@code review/package-info.java} không khai {@code notification::util}), và một con trỏ chung cho hai
 * bảng khác nhau là thứ trông giống nhau chứ không phải là một.
 *
 * <p><b>Phải mang CẢ {@code deletedAt} lẫn {@code id}.</b> Một lượt {@code deleteItems} đóng dấu N hàng
 * bằng CÙNG một {@code LocalDateTime.now(clock)} — không phải lý thuyết mà là hành vi mặc định của E1 —
 * nên {@code deletedAt} một mình không duy nhất và cả trang sẽ rơi về vế {@code id}. Đây đúng là điều
 * Giai đoạn B của F12 đã phát hiện bằng dữ liệu thật.
 *
 * <p><b>{@code id} so sánh được XUYÊN hai bảng.</b> Danh sách trash trộn {@code ReviewFolder} và
 * {@code ReviewAsset}; cả hai dùng {@code GenerationType.UUID} nên không gian id không giao nhau và một
 * thứ tự tổng theo {@code (deletedAt DESC, id DESC)} là well-defined trên hợp của hai tập.
 *
 * <p><b>Con trỏ hỏng là 400, không im lặng quay về trang đầu</b> — cùng lý lẽ F12: client gửi con trỏ rác
 * mà được trả trang đầu sẽ lặp vô hạn qua đúng một trang và không ai biết vì sao.
 */
public final class ReviewTrashCursor {

    private ReviewTrashCursor() {
    }

    private static final String SEPARATOR = "|";

    public record Position(LocalDateTime deletedAt, String id) {
    }

    /** Con trỏ trỏ tới dòng CUỐI của trang vừa trả — trang sau bắt đầu ngay sau nó. */
    public static String encode(LocalDateTime deletedAt, String id) {
        String raw = deletedAt.toString() + SEPARATOR + id;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static Position decode(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            // lastIndexOf chứ không indexOf: LocalDateTime.toString() không chứa '|', nhưng id là text
            // tự do trong schema nên tách từ phải sang trái an toàn hơn (nguyên văn lý lẽ F12).
            int separator = raw.lastIndexOf(SEPARATOR);
            if (separator <= 0 || separator == raw.length() - 1) {
                throw new AppException(ErrorCode.REVIEW_TRASH_CURSOR_INVALID);
            }
            return new Position(
                    LocalDateTime.parse(raw.substring(0, separator)),
                    raw.substring(separator + 1));
        } catch (AppException e) {
            throw e;
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new AppException(ErrorCode.REVIEW_TRASH_CURSOR_INVALID);
        }
    }
}
