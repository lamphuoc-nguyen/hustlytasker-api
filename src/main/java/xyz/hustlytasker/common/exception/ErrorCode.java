package xyz.hustlytasker.common.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode {
    // Lỗi hệ thống chung (Common Errors)
    SUCCESS(200, "Thành công", HttpStatus.OK),
    BAD_REQUEST(400, "Yêu cầu không hợp lệ", HttpStatus.BAD_REQUEST),
    UNAUTHORIZED(401, "Chưa xác thực", HttpStatus.UNAUTHORIZED),
    FORBIDDEN(403, "Không có quyền truy cập", HttpStatus.FORBIDDEN),
    NOT_FOUND(404, "Không tìm thấy tài nguyên", HttpStatus.NOT_FOUND),
    TOO_MANY_REQUESTS(429, "Thao tác quá nhiều lần, vui lòng thử lại sau", HttpStatus.TOO_MANY_REQUESTS),
    INTERNAL_SERVER_ERROR(500, "Lỗi hệ thống không xác định", HttpStatus.INTERNAL_SERVER_ERROR),

    // Lỗi nghiệp vụ (Business Errors) - Bắt đầu từ 1000
    USER_NOT_FOUND(1001, "Tài khoản không tồn tại", HttpStatus.NOT_FOUND),
    USER_ALREADY_EXISTS(1002, "Tài khoản đã tồn tại trong hệ thống", HttpStatus.BAD_REQUEST),
    INVALID_CREDENTIALS(1003, "Email/tên đăng nhập hoặc mật khẩu không chính xác", HttpStatus.UNAUTHORIZED),
    ACCOUNT_LOCKED(1004, "Tài khoản bị tạm khóa do nhập sai nhiều lần. Vui lòng thử lại sau 15 phút.", HttpStatus.FORBIDDEN),
    INVALID_TOKEN(1005, "Phiên đăng nhập không hợp lệ hoặc đã hết hạn", HttpStatus.UNAUTHORIZED),
    EXPIRED_TOKEN(1006, "Mã xác thực đã hết hạn", HttpStatus.BAD_REQUEST),
    INVALID_OTP(1007, "Mã OTP không chính xác hoặc đã bị hủy", HttpStatus.BAD_REQUEST),
    PASSWORD_POLICY_VIOLATION(1008, "Mật khẩu không đáp ứng yêu cầu an toàn", HttpStatus.BAD_REQUEST),
    EMAIL_NOT_VERIFIED(1009, "Email chưa được xác thực", HttpStatus.FORBIDDEN),
    PASSWORD_ALREADY_USED(1010, "Mật khẩu mới không được trùng với mật khẩu hiện tại", HttpStatus.BAD_REQUEST);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;

    ErrorCode(int code, String message, HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }
}