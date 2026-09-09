package xyz.hustlytasker.review;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.webhook.entity.WebhookEvent;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;
import xyz.hustlytasker.review.scheduler.ReviewUploadJanitor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

/**
 * F16 D8 — sweep <b>(d)</b> của {@link ReviewUploadJanitor}: phát lại webhook đã ghi sổ mà chưa xử lý.
 *
 * <h2>Vì sao test này phải chạy qua scheduler thật + Postgres thật, không phải Mockito</h2>
 * Vì <b>nó đã bắt được một lỗi mà Mockito về cấu trúc không thể thấy</b> (F16-2). Bản đầu của sweep gọi
 * {@code eventPublisher.publishEvent(...)} thẳng từ vòng lặp, tức ngoài mọi transaction —
 * {@code ReviewPipelineListener.onMuxWebhook} là {@code @ApplicationModuleListener}, mở ra thành
 * {@code @TransactionalEventListener(AFTER_COMMIT)}, và nó <b>bỏ qua sự kiện trong im lặng</b> khi không
 * có transaction (mặc định {@code fallbackExecution = false}). Cron sẽ chạy xanh, log "đã phát lại N
 * webhook", và không webhook nào được xử lý. Một test verify {@code publishEvent} đã được gọi thì XANH
 * ở cả hai phiên bản — nó khẳng định điều sai. Vì thế mọi assert dưới đây bám vào <b>kết quả</b>
 * ({@code processedAt} chuyển sang khác null), không bám vào lời gọi.
 *
 * <h2>Vì sao chờ bằng vòng lặp</h2>
 * {@code @ApplicationModuleListener} chạy bất đồng bộ — cùng lý do {@code ReviewPipelineIntegrationTest}
 * đã có {@code awaitUntil}. Assert ngay sau khi cron trả về là một cuộc đua.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class ReviewWebhookReenqueueIntegrationTest {

    /** Mốc đứng yên. Cửa sổ re-enqueue mặc định là 1h..7d (F16 D8). */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 2, 12, 25);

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

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private Clock clock;

    @Autowired private ReviewUploadJanitor janitor;
    @Autowired private WebhookEventRepository webhookEventRepository;
    @Autowired private EntityManager em;

    @BeforeEach
    void setUp() {
        freezeAt(NOW);
    }

    /**
     * Cốt lõi của D8, và cũng là test bắt được F16-2.
     *
     * <p><b>Payload cố ý không có {@code data.id}</b>, và việc chọn nó có lý do đọc được từ
     * {@code ReviewPipelineServiceImpl.applyWebhook}: nhánh "không có data.id" là nhánh <b>đóng dấu
     * {@code processedAt} rồi dừng</b>, còn nhánh "có assetId nhưng không khớp version nào" thì CỐ Ý
     * <i>không</i> đóng dấu — để dành cơ hội cho lượt retry sau của Mux. Chọn nhầm nhánh thứ hai thì
     * test này không bao giờ xanh, và sẽ bị đọc nhầm thành "sweep hỏng". Nhánh thứ nhất cho một dấu
     * hiệu quan sát được cho đúng câu hỏi cần hỏi — <b>sự kiện có tới được listener không</b> — mà
     * không phải dựng cả một cây workspace/asset/version chỉ để hỏi nó.
     */
    @Test
    void anUnprocessedWebhookIsActuallyRedeliveredToTheListener() {
        WebhookEvent stale = newWebhookEvent(WebhookEvent.PROVIDER_MUX, NOW.minusHours(3));

        janitor.reenqueueUnprocessedWebhooks();

        awaitUntil("webhook " + stale.getId() + " được đóng dấu processedAt",
                () -> processedAtOf(stale.getId()) != null);
    }

    // ---- cửa sổ 1h..7d ---------------------------------------------------------------------------

    @Test
    void aWebhookThatArrivedMinutesAgoIsLeftAloneBecauseTheListenerMayStillBeRunning() {
        // Cận trên của cửa sổ. Đường bình thường xử lý xong trong vài giây, nên một dòng chưa xử lý mà
        // mới đến 10 phút rất có thể đang chạy dở — phát lại nó chỉ tạo việc trùng và làm nhiễu log.
        WebhookEvent fresh = newWebhookEvent(WebhookEvent.PROVIDER_MUX, NOW.minusMinutes(10));

        janitor.reenqueueUnprocessedWebhooks();

        assertUnprocessedAfterSettling(fresh, "mới đến 10 phút — chưa vào cửa sổ re-enqueue");
    }

    @Test
    void aWebhookOlderThanTheDeadLetterWindowIsNeverRedeliveredAndIsNeverDeleted() {
        WebhookEvent ancient = newWebhookEvent(WebhookEvent.PROVIDER_MUX, NOW.minusDays(8));

        janitor.reenqueueUnprocessedWebhooks();

        assertUnprocessedAfterSettling(ancient, "quá 7 ngày — thôi phát lại");
        // Nửa quan trọng hơn: dòng PHẢI còn đó. Diagram chỉ ngừng gửi lại, tức biến một sự kiện hỏng
        // thành vô hình; F16 D8 đổi thành WARN kèm id và GIỮ dòng — đó là bằng chứng duy nhất một
        // webhook đã mất hẳn (OPEN_ITEMS H17/H19). Xoá nó ở đây sẽ là huỷ bằng chứng.
        assertTrue(webhookEventRepository.findById(ancient.getId()).isPresent(),
                "thư chết KHÔNG được xoá — nó là bằng chứng duy nhất webhook đã mất");
    }

    // ---- lỗ hổng thiết kế cũ được vá: lọc provider ------------------------------------------------

    @Test
    void aNonMuxWebhookIsNeverDispatchedIntoTheMuxHandler() {
        // Diagram bỏ vế `provider = 'mux'` vì Mux là provider duy nhất nó vẽ. Cột đó có thật, và
        // CalendarWebhookRoute (D10 — không build, nhưng có thể build sau) ghi vào đúng bảng này.
        // Không có vế lọc, dòng dưới đây sẽ bị đẩy thẳng vào handler của Mux.
        WebhookEvent calendar = newWebhookEvent("calendar", NOW.minusHours(3));
        WebhookEvent mux = newWebhookEvent(WebhookEvent.PROVIDER_MUX, NOW.minusHours(3));

        janitor.reenqueueUnprocessedWebhooks();

        awaitUntil("webhook Mux được xử lý", () -> processedAtOf(mux.getId()) != null);
        assertNull(processedAtOf(calendar.getId()),
                "sự kiện của provider khác KHÔNG được đi vào handler của Mux");
    }

    // ---- D2: idempotent ---------------------------------------------------------------------------

    @Test
    void redeliveringTheSameWebhookTwiceMarksItProcessedExactlyOnce() {
        WebhookEvent stale = newWebhookEvent(WebhookEvent.PROVIDER_MUX, NOW.minusHours(3));

        janitor.reenqueueUnprocessedWebhooks();
        awaitUntil("lượt đầu đóng dấu", () -> processedAtOf(stale.getId()) != null);
        LocalDateTime firstStamp = processedAtOf(stale.getId());

        janitor.reenqueueUnprocessedWebhooks();
        settle();

        // Đây là bằng chứng cụ thể cho câu trả lời "không cần lock" của F16 D2 trên sweep này: CAS
        // `markProcessed` (WHERE processedAt IS NULL) làm cho lần giao thứ hai thành no-op, nên mốc
        // thời gian của lần xử lý ĐẦU TIÊN không bị ghi đè.
        assertEquals(firstStamp, processedAtOf(stale.getId()),
                "lượt hai phải là no-op — mốc xử lý đầu tiên không được ghi đè");
    }

    @Test
    void anAlreadyProcessedWebhookIsOutsideTheSweepEntirely() {
        WebhookEvent done = newWebhookEvent(WebhookEvent.PROVIDER_MUX, NOW.minusHours(3));
        webhookEventRepository.markProcessed(done.getId(), NOW.minusHours(2));
        LocalDateTime stamp = processedAtOf(done.getId());
        assertNotNull(stamp);

        janitor.reenqueueUnprocessedWebhooks();
        settle();

        assertEquals(stamp, processedAtOf(done.getId()), "đã xử lý thì không nằm trong tầm quét");
    }

    // ---- hạ tầng test ----------------------------------------------------------------------------

    /**
     * Ghi thẳng qua {@code insertIfAbsent} — đúng con đường {@code recordWebhook} dùng, kể cả
     * {@code CAST(:payload AS jsonb)}. Dựng entity rồi {@code save()} sẽ đi một đường khác và không
     * ghim được gì về đường thật.
     */
    private WebhookEvent newWebhookEvent(String provider, LocalDateTime receivedAt) {
        String id = "evt_" + UUID.randomUUID();
        // `data` rỗng => applyWebhook đi vào nhánh "không có data.id" và ĐÓNG DẤU processedAt. Xem
        // javadoc của anUnprocessedWebhookIsActuallyRedeliveredToTheListener() về vì sao phải là
        // nhánh này chứ không phải nhánh "assetId không khớp version".
        String payload = "{\"id\":\"" + id + "\",\"type\":\"video.asset.errored\",\"data\":{}}";
        int inserted = webhookEventRepository.insertIfAbsent(
                id, provider, "video.asset.errored", payload, receivedAt);
        assertEquals(1, inserted, "thiết lập test hỏng: không chèn được dòng WebhookEvent");
        em.clear();
        return webhookEventRepository.findById(id).orElseThrow();
    }

    private LocalDateTime processedAtOf(String id) {
        em.clear();
        return webhookEventRepository.findById(id).orElseThrow().getProcessedAt();
    }

    /**
     * Khẳng định một dòng KHÔNG được xử lý — sau khi đã cho đường bất đồng bộ đủ thời gian chạy.
     *
     * <p>Không có {@link #settle()} thì test này xanh vì nó chạy quá nhanh chứ không phải vì code đúng:
     * assert âm tính trên một đường async luôn xanh nếu ta hỏi sớm. Đó là dạng test tệ nhất — nó khẳng
     * định điều đúng bằng một lý do sai và sẽ tiếp tục xanh sau khi code hỏng.
     */
    private void assertUnprocessedAfterSettling(WebhookEvent event, String why) {
        settle();
        assertNull(processedAtOf(event.getId()), why);
    }

    private void settle() {
        try {
            Thread.sleep(1_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Cùng khuôn {@code ReviewPipelineIntegrationTest.awaitUntil} — listener chạy bất đồng bộ. */
    private void awaitUntil(String what, java.util.function.BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Quá 15s mà vẫn chưa xảy ra: " + what);
    }

    private void freezeAt(LocalDateTime utcMoment) {
        Instant instant = utcMoment.toInstant(ZoneOffset.UTC);
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(ZoneId.of("UTC")).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }
}
