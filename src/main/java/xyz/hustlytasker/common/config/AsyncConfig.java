package xyz.hustlytasker.common.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Sở hữu {@code @EnableAsync} một cách tường minh, và bắt mọi exception thoát ra từ {@code @Async}
 * trả về void.
 *
 * <p><b>Vì sao phải có file này (HISTORY_WORK_LOG §12.2):</b> trước đây dự án KHÔNG khai
 * {@code @EnableAsync} ở đâu cả — nó đi kèm miễn phí từ {@code spring-modulith-starter-jpa}
 * ({@code EventPublicationAutoConfiguration$AsyncEnablingConfiguration}). Nghĩa là toàn bộ
 * {@code @Async} của {@code EmailServiceImpl} chạy bất đồng bộ chỉ nhờ một dependency của module
 * khác: gỡ hoặc đổi starter đó thì email lặng lẽ quay về chạy trong thread request. Từ khi
 * {@code send()} biết ném exception, sự mong manh đó không còn chấp nhận được — exception ném từ
 * một {@code @Async} KHÔNG chạy async sẽ nổ thẳng vào request signup/reset-password. Khai tường minh
 * ở đây thì hành vi không còn phụ thuộc vào starter nào đang có mặt.
 *
 * <p>Modulith tự lùi lại nhờ {@code @ConditionalOnMissingBean(AbstractAsyncConfiguration)} —
 * {@code @EnableAsync} này đăng ký đúng bean đó, nên {@code @ApplicationModuleListener} của F06 vẫn
 * chạy async như cũ.
 *
 * <p><b>Cố ý KHÔNG override {@code getAsyncExecutor()}:</b> để null thì Spring giữ nguyên
 * {@code applicationTaskExecutor} mà Boot tự cấu hình. Trả về một executor riêng ở đây sẽ đổi luôn
 * executor mặc định của MỌI {@code @Async} trong ứng dụng, gồm cả event listener của Modulith —
 * bán kính ảnh hưởng lớn hơn nhiều so với thứ ta cần.
 */
@Slf4j
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        // KHÔNG log `params` (D8): tham số của sendOtpEmail/sendVerificationEmail chính là mã OTP và
        // URL chứa token xác thực. Chỉ log tên method + loại exception + message — message của
        // EmailDeliveryException đã được viết sẵn cho an toàn (chỉ có loại email, người nhận, HTTP
        // status và body lỗi của Resend).
        return (ex, method, params) -> log.error(
                "Async {}#{} ném exception không ai bắt: {}: {}",
                method.getDeclaringClass().getSimpleName(), method.getName(),
                ex.getClass().getSimpleName(), ex.getMessage());
    }
}
