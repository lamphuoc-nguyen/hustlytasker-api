package xyz.hustlytasker.common.exception;

import lombok.Getter;

@Getter
public class AppException extends RuntimeException {
    private final ErrorCode errorCode;

    public AppException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /**
     * AF G (2026-09-14): cùng mã lỗi nhưng message nối thêm lý do cụ thể ("Cấu hình bảng giá không hợp lệ: tiers[1].maxSeconds
     * phải > 0"). Chỉ dùng cho lỗi validate mà client cần biết SỬA Ở ĐÂU; không đưa dữ liệu nội bộ vào {@code detail}.
     * {@code GlobalExceptionHandler} trả {@code getMessage()} nên constructor cũ không đổi hành vi.
     */
    public AppException(ErrorCode errorCode, String detail) {
        super(detail == null || detail.isBlank() ? errorCode.getMessage() : errorCode.getMessage() + ": " + detail);
        this.errorCode = errorCode;
    }
}