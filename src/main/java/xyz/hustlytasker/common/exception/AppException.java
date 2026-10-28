package xyz.hustlytasker.common.exception;

import lombok.Getter;

import java.util.Map;

@Getter
public class AppException extends RuntimeException {
    private final ErrorCode errorCode;

    /**
     * Invoice editor (2026-10-17) — the field(s) of the request the error is about, {@code path → message}, returned as the
     * error body's {@code data} by {@code GlobalExceptionHandler}: the same shape a bean-validation 400 already returns, so a
     * form maps both to its inputs the same way. Null for every error that is not about one field (all of them before).
     */
    private final Map<String, String> fieldErrors;

    public AppException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
        this.fieldErrors = null;
    }

    /**
     * AF G (2026-09-14): cùng mã lỗi nhưng message nối thêm lý do cụ thể ("Cấu hình bảng giá không hợp lệ: tiers[1].maxSeconds
     * phải > 0"). Chỉ dùng cho lỗi validate mà client cần biết SỬA Ở ĐÂU; không đưa dữ liệu nội bộ vào {@code detail}.
     * {@code GlobalExceptionHandler} trả {@code getMessage()} nên constructor cũ không đổi hành vi.
     */
    public AppException(ErrorCode errorCode, String detail) {
        super(detail == null || detail.isBlank() ? errorCode.getMessage() : errorCode.getMessage() + ": " + detail);
        this.errorCode = errorCode;
        this.fieldErrors = null;
    }

    private AppException(ErrorCode errorCode, String field, boolean onField) {
        super(errorCode.getMessage() + ": " + field);
        this.errorCode = errorCode;
        this.fieldErrors = Map.of(field, errorCode.getMessage());
    }

    /**
     * An error about ONE field of the request, named by its path ({@code dueDate}, {@code billTo.email}, {@code items[2]}):
     * the message reads {@code "<code message>: <path>"} (AF G style) and the body's {@code data} is
     * {@code {"<path>": "<code message>"}}. The path is the request's own field name — never a value the caller sent.
     */
    public static AppException onField(ErrorCode errorCode, String field) {
        if (field == null || field.isBlank()) {
            return new AppException(errorCode);
        }
        return new AppException(errorCode, field, true);
    }
}
