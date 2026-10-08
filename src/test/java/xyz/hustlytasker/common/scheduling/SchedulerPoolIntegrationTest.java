package xyz.hustlytasker.common.scheduling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OC E2 — pool scheduler lớn hơn 1, và điều nó KHÔNG đổi. Chạy trên đúng bean {@link TaskScheduler} của app (bean mà mọi
 * {@code @Scheduled} dùng), không phải một scheduler dựng tay: đổi cấu hình (vd bật virtual thread ⇒ Spring Boot đổi sang
 * {@code SimpleAsyncTaskScheduler}) thì chính các test này đỏ.
 *
 * <ol>
 *   <li>Pool đúng số cấu hình ({@code spring.task.scheduling.pool.size}).</li>
 *   <li>Một job đang kẹt không chặn job khác — lý do của E2: purge/digest/đối soát gọi mạng không được làm trễ
 *       {@code reconcileStuckProcessingVersions} (10 phút, độ trễ người dùng thấy).</li>
 *   <li><b>Ghim</b> điều javadoc {@code HustlytaskerApiApplication} dựa vào (đo lúc chốt Q-OC-17): còn thread rảnh thì một cron
 *       vẫn không bao giờ tự chồng lên chính nó — lượt kế chỉ được lên lịch sau khi lượt đang chạy xong.</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class SchedulerPoolIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired
    private TaskScheduler taskScheduler;

    @Test
    void theSchedulerHasTheConfiguredPoolSize() {
        ThreadPoolTaskScheduler scheduler = assertInstanceOf(ThreadPoolTaskScheduler.class, taskScheduler);
        assertEquals(2, scheduler.getPoolSize(), "application.yml spring.task.scheduling.pool.size (OC E2)");
        assertTrue(scheduler.getThreadNamePrefix().startsWith("hustly-cron-"));
    }

    @Test
    void aBlockedJobDoesNotBlockAnotherJob() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch blockedStarted = new CountDownLatch(1);
        CountDownLatch otherRan = new CountDownLatch(1);
        try {
            taskScheduler.schedule(() -> {
                blockedStarted.countDown();
                awaitQuietly(release);
            }, Instant.now());
            assertTrue(blockedStarted.await(10, TimeUnit.SECONDS), "job kẹt phải bắt đầu");

            taskScheduler.schedule(otherRan::countDown, Instant.now());
            assertTrue(otherRan.await(5, TimeUnit.SECONDS),
                    "pool 1 ⇒ job thứ hai xếp hàng sau job kẹt; pool ≥ 2 ⇒ chạy ngay trên thread còn rảnh");
        } finally {
            release.countDown();
        }
    }

    @Test
    void aCronJobNeverOverlapsItselfEvenWithAFreeThread() throws Exception {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        AtomicInteger runs = new AtomicInteger();
        // Nổ mỗi giây, mỗi lượt 2,5 s: nếu scheduler cho chồng, thread thứ hai (đang rảnh) sẽ nhận lượt kế ngay.
        ScheduledFuture<?> future = taskScheduler.schedule(() -> {
            maxConcurrent.accumulateAndGet(running.incrementAndGet(), Math::max);
            runs.incrementAndGet();
            try {
                Thread.sleep(2500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                running.decrementAndGet();
            }
        }, new CronTrigger("* * * * * *"));
        try {
            Thread.sleep(6500);
        } finally {
            future.cancel(false);
        }
        assertTrue(runs.get() >= 2, "cron phải chạy lại sau khi lượt trước xong (runs=" + runs.get() + ")");
        assertEquals(1, maxConcurrent.get(), "một cron không bao giờ tự chồng lên chính nó trong một instance");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
