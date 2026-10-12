package xyz.hustlytasker.common.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.TaskManagementConfigUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N68 (Q-CI-1 = a) — {@code @EnableScheduling} bật/tắt được bằng {@code app.scheduling.enabled}, mặc định BẬT.
 *
 * <p>Test tích hợp đặt {@code false} (src/test/resources/application.properties): khi context được dùng lại giữa các lớp
 * test, cron của một context đang nằm trong cache sẽ chạy trên DB chung trong lúc lớp khác đang test. Prod không đặt
 * khoá này ⇒ vẫn bật; {@code ProdProfileSafeDefaultsTest} ghim điều đó.
 */
class SchedulingConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SchedulingConfig.class);

    @Test
    void schedulingIsOnWhenThePropertyIsMissing() {
        runner.run(ctx -> assertThat(ctx).hasBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME));
    }

    @Test
    void schedulingIsOnWhenThePropertyIsTrue() {
        runner.withPropertyValues("app.scheduling.enabled=true")
                .run(ctx -> assertThat(ctx).hasBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME));
    }

    @Test
    void schedulingIsOffWhenThePropertyIsFalse() {
        runner.withPropertyValues("app.scheduling.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME));
    }
}
