package xyz.hustlytasker.notification.scheduler;

import jakarta.persistence.EntityManager;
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
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

/**
 * F16 D4 — {@link NotificationCleanupScheduler}, hai sweep theo tuổi.
 *
 * <h2>Vì sao phải là integration test với Postgres thật, không phải Mockito</h2>
 * Bài học F04-1, mà javadoc {@code GuestShareJanitor} đã ghi lại: một query {@code @Modifying} gọi từ
 * {@code @Scheduled} <b>mà không có transaction</b> ném {@code TransactionRequiredException}, exception
 * đó bị nuốt, và cron chạy "xanh" mà không dọn được dòng nào. Một unit test gọi thẳng repository giả
 * <b>không thể</b> thấy lỗi đó — nó chỉ lộ khi lời gọi đi qua đúng proxy thật với đúng DB thật. Vì thế
 * mọi test dưới đây gọi {@link NotificationCleanupScheduler#cleanupExpiredNotifications()}, không gọi
 * repository.
 *
 * <h2>Vì sao dịch ĐỒNG HỒ chứ không dựng dòng dữ liệu cũ</h2>
 * {@code Notification.createdAt} mang {@code @CreatedDate} — Spring Data auditing GHI ĐÈ nó lúc persist
 * bằng đồng hồ HỆ THỐNG, nên "tạo một thông báo 31 ngày tuổi" là việc không làm được từ phía test. Cách
 * duy nhất còn lại (và cũng là cách {@code ReviewUploadJanitorIntegrationTest} đã dùng): tạo dòng ở
 * hiện tại, rồi <b>đọc lại {@code createdAt} thật từ DB</b> và neo đồng hồ tiêm được vào đúng mốc muốn
 * kiểm. Đọc lại là bắt buộc — Postgres cắt {@code timestamp} về micro-giây còn Java giữ nano-giây, nên
 * so hai giá trị "cùng lúc" mà không đọc lại là cách sinh ra một test chập chờn.
 *
 * <h2>Vì sao có test biên</h2>
 * Một cửa sổ lưu trữ sai một đơn vị <b>xoá dữ liệu thật và không báo lỗi gì</b>. Nên mỗi sweep được ghim
 * ở cả ba vị trí quanh ngưỡng: chưa tới, đúng ngưỡng, và qua ngưỡng một giây.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class NotificationCleanupSchedulerIntegrationTest {

    private static final int ARCHIVED_RETENTION_DAYS = 30;
    private static final int READ_RETENTION_DAYS = 90;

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

    @Autowired private NotificationCleanupScheduler scheduler;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private EntityManager em;

    // ---- sweep "archived", cửa sổ 30 ngày ---------------------------------------------------------

    @Test
    void anArchivedNotificationSurvivesUntilItsWindowHasFullyPassed() {
        Notification n = newNotification(archived());
        LocalDateTime bornAt = createdAtFromDatabase(n);

        freezeAt(bornAt.plusDays(ARCHIVED_RETENTION_DAYS).minusDays(1));
        scheduler.cleanupExpiredNotifications();
        assertTrue(existsInDatabase(n), "còn 1 ngày nữa mới tới hạn — không được dọn");

        // Đúng ngưỡng: vị ngữ là `createdAt < cutoff`, và ở đây cutoff BẰNG createdAt. Dòng phải sống.
        // Đây là nửa của phép kiểm biên mà một lỗi `<=` sẽ làm đỏ, còn `<` thì xanh.
        freezeAt(bornAt.plusDays(ARCHIVED_RETENTION_DAYS));
        scheduler.cleanupExpiredNotifications();
        assertTrue(existsInDatabase(n), "đúng ngưỡng vẫn chưa QUÁ hạn — vị ngữ là `<`, không phải `<=`");

        freezeAt(bornAt.plusDays(ARCHIVED_RETENTION_DAYS).plusSeconds(1));
        scheduler.cleanupExpiredNotifications();
        assertFalse(existsInDatabase(n), "qua ngưỡng 1 giây thì phải bị dọn");
    }

    @Test
    void anArchivedNotificationIsNotSpared90DaysJustBecauseItWasAlsoRead() {
        // Một dòng vừa đọc vừa lưu trữ thuộc về cửa sổ NGẮN hơn (30 ngày). Nếu nó rơi nhầm vào sweep
        // "read" thì sẽ sống thêm 60 ngày, và con số log của mỗi sweep hết ý nghĩa — đó chính là lý do
        // `deleteReadOlderThan` mang vế `isArchived = false`.
        Notification n = newNotification(both -> {
            both.setArchived(true);
            both.setRead(true);
        });
        LocalDateTime bornAt = createdAtFromDatabase(n);

        freezeAt(bornAt.plusDays(ARCHIVED_RETENTION_DAYS).plusSeconds(1));
        scheduler.cleanupExpiredNotifications();

        assertFalse(existsInDatabase(n), "đã lưu trữ thì theo cửa sổ 30 ngày, không phải 90");
    }

    // ---- sweep "read", cửa sổ 90 ngày -------------------------------------------------------------

    @Test
    void aReadNotificationSurvivesUntilItsOwnLongerWindowHasPassed() {
        Notification n = newNotification(read());
        LocalDateTime bornAt = createdAtFromDatabase(n);

        // Quá hạn của sweep 30 ngày nhưng CHƯA quá hạn của sweep 90 ngày: phải sống. Test này là thứ
        // duy nhất phân biệt được "hai cửa sổ khác nhau" với "một cửa sổ dùng chung".
        freezeAt(bornAt.plusDays(ARCHIVED_RETENTION_DAYS).plusDays(1));
        scheduler.cleanupExpiredNotifications();
        assertTrue(existsInDatabase(n), "đã đọc mà chưa lưu trữ thì theo cửa sổ 90 ngày");

        freezeAt(bornAt.plusDays(READ_RETENTION_DAYS).plusSeconds(1));
        scheduler.cleanupExpiredNotifications();
        assertFalse(existsInDatabase(n), "qua 90 ngày thì phải bị dọn");
    }

    @Test
    void anUnreadNotificationIsNeverSweptNoMatterHowOld() {
        // Vì bảng không có cột `readAt`, cả hai sweep khoá theo `createdAt` — nên câu hỏi "xấp xỉ này có
        // bao giờ dọn nhầm một thông báo CHƯA đọc không" là câu hỏi đắt nhất của D4. Câu trả lời phải là
        // không, và nó phải được ghim chứ không chỉ được lập luận.
        Notification n = newNotification(untouched -> { });
        LocalDateTime bornAt = createdAtFromDatabase(n);

        freezeAt(bornAt.plusYears(5));
        scheduler.cleanupExpiredNotifications();

        assertTrue(existsInDatabase(n), "chưa đọc, chưa lưu trữ — không sweep nào được chạm tới");
    }

    // ---- D2: idempotent, và đó là toàn bộ lý do không có lock nào ----------------------------------

    @Test
    void runningTheSweepTwiceIsANoOpTheSecondTime() {
        Notification doomed = newNotification(archived());
        Notification kept = newNotification(untouched -> { });
        LocalDateTime bornAt = createdAtFromDatabase(doomed);

        freezeAt(bornAt.plusDays(ARCHIVED_RETENTION_DAYS).plusSeconds(1));
        scheduler.cleanupExpiredNotifications();
        scheduler.cleanupExpiredNotifications();

        // Bằng chứng cụ thể cho câu trả lời "không cần lock" của F16 D2: lượt thứ hai không tìm thấy gì,
        // không ném gì, và không đụng tới dòng không thuộc phạm vi.
        assertFalse(existsInDatabase(doomed), "lượt đầu đã dọn");
        assertTrue(existsInDatabase(kept), "lượt thứ hai không được lan sang dòng ngoài phạm vi");
    }

    // ---- hạ tầng test ----------------------------------------------------------------------------

    private static java.util.function.Consumer<Notification> archived() {
        return n -> n.setArchived(true);
    }

    private static java.util.function.Consumer<Notification> read() {
        return n -> n.setRead(true);
    }

    /** Mỗi test dựng user riêng: hai sweep quét TOÀN hệ thống, nên assert phải bám dòng của chính nó. */
    private Notification newNotification(java.util.function.Consumer<Notification> tweak) {
        String username = "cleanup_" + UUID.randomUUID();
        User owner = userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        Notification n = Notification.builder()
                .userId(owner.getId()).type(NotificationType.TASK_ASSIGNED)
                .title("dọn dẹp").body("nội dung").build();
        tweak.accept(n);
        return notificationRepository.saveAndFlush(n);
    }

    /**
     * Đọc lại từ DB, KHÔNG dùng giá trị trong bộ nhớ: Postgres cắt {@code timestamp} về micro-giây còn
     * {@code LocalDateTime} của Java giữ nano-giây, nên mốc trong bộ nhớ có thể MUỘN HƠN mốc đã lưu vài
     * trăm nano — đủ để một phép so "đúng ngưỡng" lật kết quả.
     */
    private LocalDateTime createdAtFromDatabase(Notification n) {
        em.clear();
        return notificationRepository.findById(n.getId()).orElseThrow().getCreatedAt();
    }

    private boolean existsInDatabase(Notification n) {
        em.clear();
        return notificationRepository.findById(n.getId()).isPresent();
    }

    /**
     * Đồng hồ đứng yên ở một mốc UTC. {@code doAnswer} cho {@code withZone} là bắt buộc chứ không phải
     * phong cách — scheduler tính ngưỡng qua {@code clock.withZone(ZoneOffset.UTC)} (D3), và một mock
     * không stub method đó sẽ trả {@code null} rồi ném NPE ngay dòng đầu. Cùng khuôn
     * {@code NotificationSchedulerIntegrationTest} đã dùng.
     */
    private void freezeAt(LocalDateTime utcMoment) {
        java.time.Instant instant = utcMoment.toInstant(ZoneOffset.UTC);
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(ZoneId.of("UTC")).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }
}
