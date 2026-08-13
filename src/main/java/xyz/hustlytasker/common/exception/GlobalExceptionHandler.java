package xyz.hustlytasker.common.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import xyz.hustlytasker.common.dto.response.ApiResponse;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // 1. Xử lý các Exception nghiệp vụ do chính mình ném ra (AppException)
    @ExceptionHandler(AppException.class)
    public ResponseEntity<ApiResponse<Void>> handleAppException(AppException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        log.warn("AppException: {}", errorCode.getMessage());

        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(errorCode.getCode())
                        .message(errorCode.getMessage())
                        .build());
    }

    // 2. Xử lý lỗi Validate Data (khi dùng @Valid ở DTO)
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Map<String, String>>> handleValidationExceptions(MethodArgumentNotValidException ex) {
        Map<String, String> errors = new HashMap<>();
        ex.getBindingResult().getAllErrors().forEach((error) -> {
            String fieldName = ((FieldError) error).getField();
            String errorMessage = error.getDefaultMessage();
            errors.put(fieldName, errorMessage);
        });

        log.warn("Validation Error: {}", errors);

        return ResponseEntity
                .status(ErrorCode.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.<Map<String, String>>builder()
                        .code(ErrorCode.BAD_REQUEST.getCode())
                        .message(ErrorCode.BAD_REQUEST.getMessage())
                        .data(errors) // Trả về chi tiết field nào lỗi cho frontend
                        .build());
    }

    // 3. Backstop cho vi phạm ràng buộc DB chưa lường trước (F02-1). Mọi chỗ ĐÃ biết trước khả năng
    // đụng constraint đều tự catch và dịch sang ErrorCode nghiệp vụ riêng của nó (createWorkspace,
    // rollover, restoreWorkspace, createOrReinvite, requestCrossTeamAccess); handler này chỉ để một
    // constraint bị bỏ sót không lộ ra ngoài thành 500 kèm traceId. Vẫn log ở mức error vì lọt tới
    // đây nghĩa là có 1 path chưa được xử lý tường minh.
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(
            org.springframework.dao.DataIntegrityViolationException ex, HttpServletRequest req) {
        String traceId = UUID.randomUUID().toString();
        log.error("[{}] Unhandled DataIntegrityViolationException at {}", traceId, req.getRequestURI(), ex);

        return ResponseEntity
                .status(ErrorCode.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(ErrorCode.BAD_REQUEST.getCode())
                        .message("Dữ liệu vi phạm ràng buộc, vui lòng kiểm tra lại.")
                        .traceId(traceId)
                        .build());
    }

    // 4. Xử lý tất cả các lỗi Runtime chưa lường trước được (tránh lộ stacktrace cho user)
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGlobalException(Exception ex, HttpServletRequest req) {
        String traceId = UUID.randomUUID().toString();
        log.error("[{}] Unhandled exception at {}", traceId, req.getRequestURI(), ex); // Log chi tiết lỗi cho Dev xem

        return ResponseEntity
                .status(ErrorCode.INTERNAL_SERVER_ERROR.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(ErrorCode.INTERNAL_SERVER_ERROR.getCode())
                        .message("Đã có lỗi xảy ra. Vui lòng liên hệ quản trị viên.")
                        .traceId(traceId) // Client có thể dùng traceId này báo cho Dev
                        .build());
    }
}