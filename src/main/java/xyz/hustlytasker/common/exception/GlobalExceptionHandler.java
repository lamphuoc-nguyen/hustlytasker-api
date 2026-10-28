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
    public ResponseEntity<ApiResponse<Map<String, String>>> handleAppException(AppException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        log.warn("AppException: {}", ex.getMessage());

        // AF G: AppException(code, detail) nối lý do vào message; constructor một tham số cho ra đúng errorCode.getMessage() như trước.
        // Invoice editor: an error about one field (AppException.onField) also returns {"<path>": "<message>"} as data, the
        // shape of a bean-validation 400; every other error has no data (omitted, NON_NULL) exactly as before.
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.<Map<String, String>>builder()
                        .code(errorCode.getCode())
                        .message(ex.getMessage())
                        .data(ex.getFieldErrors())
                        .build());
    }

    /**
     * AF G (2026-09-14): body JSON không đọc được — sai cú pháp, hoặc kiểu không khớp DTO (vd. {@code config} là chuỗi/số thay vì
     * object, đúng lá chắn P4-29 "Jackson từ chối scalar ở tầng bind"). Trước đây rơi xuống {@code handleGlobalException} ⇒ 500 kèm
     * traceId cho một lỗi hoàn toàn thuộc về client. 400 + mã BAD_REQUEST chung, không lộ chi tiết parser.
     */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotReadable(
            org.springframework.http.converter.HttpMessageNotReadableException ex, HttpServletRequest req) {
        log.warn("Unreadable request body at {}: {}", req.getRequestURI(), ex.getMostSpecificCause().getMessage());
        return ResponseEntity
                .status(ErrorCode.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(ErrorCode.BAD_REQUEST.getCode())
                        .message("Nội dung yêu cầu không đọc được — kiểm tra cú pháp JSON và kiểu dữ liệu của từng trường")
                        .build());
    }

    /**
     * P8 F1b — file vượt {@code spring.servlet.multipart.max-file-size}.
     *
     * <p>⚠️ Exception này được ném từ <b>NGOÀI</b> controller: Spring/Tomcat phát hiện lúc parse
     * multipart, trước khi method nào của ứng dụng chạy. Không bắt ở đây thì nó rơi vào
     * {@code handleUncaught} bên dưới và người dùng nhận <b>500</b> cho một thao tác hoàn toàn bình
     * thường (chọn nhầm ảnh to). Đây đúng là cái bẫy mà mục F1b của checklist đã cảnh báo trước.
     *
     * <p>Trả cùng mã {@code IMAGE_INVALID_OR_TOO_LARGE} (1242) với cổng kiểm dung lượng bên trong
     * {@code MediaService}: với người dùng thì "ảnh quá lớn" là một chuyện, dù nó bị chặn ở tầng
     * nào — hai mã khác nhau cho cùng một nguyên nhân chỉ làm client phải xử lý hai nhánh.
     */
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSizeExceeded(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
        ErrorCode errorCode = ErrorCode.IMAGE_INVALID_OR_TOO_LARGE;
        log.warn("Upload vượt giới hạn multipart: {}", ex.getMessage());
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

    /**
     * 3b. Tham số sai KIỂU trong URL (query param hoặc path variable) — {@code ?from=hôm-qua},
     * {@code /clients/abc}, một enum viết sai chính tả.
     *
     * <p><b>Trước handler này, mọi trường hợp đó trả 500</b> qua backstop {@code Exception} bên dưới:
     * Spring ném {@code MethodArgumentTypeMismatchException} khi bind thất bại, và không handler nào
     * nhận nó. Người gõ sai một tham số nhận về "Đã có lỗi xảy ra, vui lòng liên hệ quản trị viên" kèm
     * traceId, còn log server ghi một dòng ERROR cho một thứ hoàn toàn không phải lỗi của server.
     *
     * <p><b>Phạm vi ảnh hưởng RỘNG HƠN chỗ tìm ra nó (P7-13).</b> Lỗi này có từ trước P7 và chạm mọi
     * endpoint có tham số không phải String: {@code @PathVariable Integer clientId}
     * ({@code ClientController}, {@code ClientShareLinkAdminController}), {@code @RequestParam Integer
     * clientId} ({@code FinanceInvoiceController}, {@code FinancePaymentController}), ... P7 chỉ là chỗ
     * ĐẦU TIÊN của repo bind một tham số ngày, nên là chỗ đầu tiên có test chạm vào nhánh này.
     *
     * <p>Log ở mức {@code warn} chứ không {@code error}, và KHÔNG kèm traceId: đây là lỗi đầu vào của
     * client, không phải sự cố cần ai đó đi tra. Thông báo nêu TÊN tham số chứ không nêu GIÁ TRỊ — giá
     * trị là dữ liệu người dùng gửi lên và không nên quay lại trong response hay log.
     */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex,
            HttpServletRequest req) {
        log.warn("Tham số sai kiểu tại {} — tham số '{}'", req.getRequestURI(), ex.getName());

        return ResponseEntity
                .status(ErrorCode.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(ErrorCode.BAD_REQUEST.getCode())
                        .message("Tham số '" + ex.getName() + "' không đúng định dạng.")
                        .build());
    }

    /**
     * 3c. Không route nào khớp — URL gõ sai, frontend gọi một endpoint mà bản API đang chạy chưa có (vd image chưa
     * rebuild sau khi thêm endpoint), hay máy quét dò {@code /socket.io/}. Spring 6 ném {@code NoResourceFoundException}
     * (resource handler tĩnh là chỗ cuối cùng thử khớp).
     *
     * <p><b>Trước handler này nó rơi xuống backstop {@code Exception} bên dưới</b> ⇒ 500 "Đã có lỗi xảy ra…" kèm traceId
     * và một dòng ERROR đầy stacktrace: một route không tồn tại trông y hệt sự cố máy chủ, cả với người dùng lẫn người
     * đọc log. Trả 404 {@code NOT_FOUND}, log {@code debug} — không phải lỗi server, và máy quét gọi liên tục sẽ làm
     * ngập log nếu để {@code warn}.
     */
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResourceFound(
            org.springframework.web.servlet.resource.NoResourceFoundException ex, HttpServletRequest req) {
        log.debug("Không có route cho {} {}", req.getMethod(), req.getRequestURI());

        return ResponseEntity
                .status(ErrorCode.NOT_FOUND.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(ErrorCode.NOT_FOUND.getCode())
                        .message(ErrorCode.NOT_FOUND.getMessage())
                        .build());
    }

    /**
     * 3d (N75). Đúng đường dẫn nhưng sai HTTP method — {@code GET} vào một route chỉ có {@code POST} (vd
     * {@code GET /api/v1/webhooks/paddle}, máy quét, công cụ thử API). Trước handler này nó rơi xuống backstop bên dưới
     * ⇒ 500 kèm traceId và một dòng ERROR đầy stacktrace, cùng loại bẫy với 3c. Trả 405 + header {@code Allow} (RFC 9110
     * bắt buộc với 405), log {@code debug} như 3c vì máy quét gọi liên tục.
     */
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
            org.springframework.web.HttpRequestMethodNotSupportedException ex, HttpServletRequest req) {
        log.debug("Sai method {} cho {}", req.getMethod(), req.getRequestURI());
        ErrorCode errorCode = ErrorCode.METHOD_NOT_ALLOWED;
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        if (ex.getSupportedHttpMethods() != null) {
            headers.setAllow(ex.getSupportedHttpMethods());
        }
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .headers(headers)
                .body(ApiResponse.<Void>builder()
                        .code(errorCode.getCode())
                        .message(errorCode.getMessage())
                        .build());
    }

    /**
     * 3e (N75). Content-Type mà endpoint không nhận — gửi {@code text/plain} tới endpoint JSON. Lỗi của client: 415,
     * {@code warn}, không traceId (cùng lý lẽ 3b).
     */
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotSupported(
            org.springframework.web.HttpMediaTypeNotSupportedException ex, HttpServletRequest req) {
        log.warn("Content-Type {} không được nhận tại {}", ex.getContentType(), req.getRequestURI());
        ErrorCode errorCode = ErrorCode.UNSUPPORTED_MEDIA_TYPE;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(errorCode.getCode())
                        .message(errorCode.getMessage())
                        .build());
    }

    /**
     * 3f (N75, cùng lỗ). Thiếu tham số query bắt buộc ({@code @RequestParam} không có {@code required = false}). Trước
     * đây cũng thành 500. Trả 400 nêu TÊN tham số (như 3b), {@code warn}, không traceId.
     */
    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParameter(
            org.springframework.web.bind.MissingServletRequestParameterException ex, HttpServletRequest req) {
        log.warn("Thiếu tham số '{}' tại {}", ex.getParameterName(), req.getRequestURI());
        return ResponseEntity
                .status(ErrorCode.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .code(ErrorCode.BAD_REQUEST.getCode())
                        .message("Thiếu tham số '" + ex.getParameterName() + "'.")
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