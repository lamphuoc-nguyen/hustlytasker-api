package xyz.hustlytasker.auth.service;

/**
 * Gửi email thất bại sau khi đã thử lại hết số lần cho phép.
 *
 * <p>Cố ý KHÔNG kế thừa {@code AppException}: đây không phải lỗi nghiệp vụ trả về cho client mà là
 * sự cố hạ tầng. Mọi method của {@link EmailService} đều {@code @Async}, nên exception này không bao
 * giờ tới được thread của request — nó kết thúc ở
 * {@code AsyncConfig#getAsyncUncaughtExceptionHandler}.
 *
 * <p><b>Message của exception này đi thẳng vào log</b>, nên chỉ được chứa loại email, người nhận,
 * HTTP status và body lỗi của Resend. KHÔNG được chứa OTP, token hay HTML của email (D8).
 */
public class EmailDeliveryException extends RuntimeException {

    public EmailDeliveryException(String message, Throwable cause) {
        super(message, cause);
    }
}
