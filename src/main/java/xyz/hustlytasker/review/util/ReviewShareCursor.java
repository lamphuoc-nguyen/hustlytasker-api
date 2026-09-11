package xyz.hustlytasker.review.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;

/**
 * RV F2 — con trỏ keyset của {@code GET /api/v1/review/shares}, khoá {@code (createdAt DESC, id DESC)}. Cùng khuôn
 * {@link ReviewTrashCursor} (P6 E3) và cố ý là một class riêng: hai danh sách sắp theo hai cột khác nhau và trả hai mã lỗi
 * khác nhau — một con trỏ "chung" chỉ trông giống nhau chứ không phải là một. Mang cả {@code id} vì nhiều link có thể được
 * tạo trong cùng một mili-giây (tạo hàng loạt), và con trỏ hỏng là 400 chứ không im lặng quay về trang đầu.
 */
public final class ReviewShareCursor {

    private ReviewShareCursor() {
    }

    private static final String SEPARATOR = "|";

    public record Position(LocalDateTime createdAt, String id) {
    }

    /** Con trỏ trỏ tới dòng CUỐI của trang vừa trả — trang sau bắt đầu ngay sau nó. */
    public static String encode(LocalDateTime createdAt, String id) {
        String raw = createdAt.toString() + SEPARATOR + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static Position decode(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int separator = raw.lastIndexOf(SEPARATOR);
            if (separator <= 0 || separator == raw.length() - 1) {
                throw new AppException(ErrorCode.REVIEW_SHARE_CURSOR_INVALID);
            }
            return new Position(LocalDateTime.parse(raw.substring(0, separator)), raw.substring(separator + 1));
        } catch (AppException e) {
            throw e;
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new AppException(ErrorCode.REVIEW_SHARE_CURSOR_INVALID);
        }
    }
}
