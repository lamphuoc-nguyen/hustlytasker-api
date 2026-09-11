package xyz.hustlytasker.review.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.ReviewChildrenSort;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;

/**
 * RV G4 — con trỏ keyset của danh sách asset trong một thư mục. Cùng khuôn {@link ReviewShareCursor}/{@link ReviewTrashCursor}
 * nhưng khoá sắp là ĐỘNG (7 khoá × 2 chiều), nên con trỏ mang theo chính {@code sort|dir} đã sinh ra nó: dùng con trỏ của
 * "tên tăng dần" cho "dung lượng giảm dần" là 400 {@code 1322}, không phải một trang lặng lẽ sai.
 *
 * <p>Giá trị khoá là thứ DB đã tính (cột thứ ba của câu SELECT — {@code lower()} của Postgres, không phải
 * {@code toLowerCase()} của Java), nên trang sau so đúng với cùng một hàm. Hệ cũ dùng id asset trần làm con trỏ; client chỉ
 * gửi lại {@code nextCursor} nguyên văn nên đổi sang chuỗi opaque không đổi hợp đồng người gọi.
 */
public final class ReviewChildrenCursor {

    private ReviewChildrenCursor() {
    }

    private static final String SEPARATOR = "|";

    public record Position(Object value, String id) {
    }

    public static String encode(ReviewChildrenSort sort, boolean ascending, Object value, String id) {
        String raw = sort.param() + SEPARATOR + (ascending ? "asc" : "desc") + SEPARATOR + value + SEPARATOR + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Giá trị ở giữa có thể chứa {@code |} (tên tệp) — cắt hai dấu đầu và dấu cuối, phần còn lại là giá trị. */
    public static Position decode(String cursor, ReviewChildrenSort sort, boolean ascending) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int first = raw.indexOf(SEPARATOR);
            int second = first < 0 ? -1 : raw.indexOf(SEPARATOR, first + 1);
            int last = raw.lastIndexOf(SEPARATOR);
            if (first <= 0 || second < 0 || last <= second || last == raw.length() - 1) {
                throw invalid();
            }
            if (!sort.param().equals(raw.substring(0, first))
                    || !(ascending ? "asc" : "desc").equals(raw.substring(first + 1, second))) {
                throw invalid();
            }
            String value = raw.substring(second + 1, last);
            return new Position(parse(sort.valueType(), value), raw.substring(last + 1));
        } catch (AppException e) {
            throw e;
        } catch (RuntimeException e) {
            throw invalid();
        }
    }

    private static Object parse(ReviewChildrenSort.ValueType type, String value) {
        return switch (type) {
            case STRING -> value;
            case TIMESTAMP -> LocalDateTime.parse(value);
            case INT -> Integer.valueOf(value);
            case LONG -> Long.valueOf(value);
        };
    }

    private static AppException invalid() {
        return new AppException(ErrorCode.REVIEW_CHILDREN_CURSOR_INVALID);
    }
}
