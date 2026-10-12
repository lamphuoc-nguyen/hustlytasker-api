package xyz.hustlytasker.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Sở hữu {@code @EnableScheduling} (trước N68 nằm trên {@code HustlytaskerApiApplication}; javadoc lịch cron và lý do
 * pool = 2 vẫn ở đó). Bật/tắt bằng {@code app.scheduling.enabled}, <b>mặc định BẬT</b> — prod không đặt khoá này.
 *
 * <p><b>Vì sao có công tắc (N68, Q-CI-1 = a):</b> test tích hợp dùng lại Spring context giữa các lớp; cron của một
 * context đang nằm trong cache (có cái chạy mỗi phút) sẽ chạy trên DB chung trong lúc lớp khác đang test. Test đặt
 * {@code false} trong {@code src/test/resources/application.properties}; test cần cron thì gọi thẳng method của job.
 * Tắt thì Boot cũng không tạo bean {@code TaskScheduler} (nó chỉ cấu hình khi {@code @EnableScheduling} có mặt) —
 * {@code SchedulerPoolIntegrationTest} bật lại cho riêng nó.
 *
 * <p>{@code ProdProfileSafeDefaultsTest} ghim: {@code application.yml} và {@code application-prod.yml} không được tắt.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
