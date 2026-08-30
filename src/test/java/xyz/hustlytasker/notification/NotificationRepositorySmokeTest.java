package xyz.hustlytasker.notification;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.util.NotificationUnsubscribeTokenUtil;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Testcontainers
@Transactional
class NotificationRepositorySmokeTest {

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
    private NotificationRepository notificationRepository;

    @Autowired
    private NotificationPreferenceRepository preferenceRepository;

    @Autowired
    private NotificationUnsubscribeTokenUtil tokenUtil;

    @Autowired
    private UserRepository userRepository;

    @PersistenceContext
    private EntityManager em;

    private String newUser() {
        String username = "u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").displayName(username)
                .role(UserRole.USER).sessionVersion(0).build()).getId();
    }

    private Notification save(String userId, String taskId, NotificationType type, boolean read, boolean archived,
                              LocalDateTime createdAt, LocalDateTime emailSentAt) {
        Notification n = Notification.builder()
                .userId(userId).taskId(taskId).type(type)
                .title("t").body("b")
                .isRead(read).isArchived(archived)
                .emailSentAt(emailSentAt)
                .metadata("{\"k\":1}")
                .build();
        Notification saved = notificationRepository.saveAndFlush(n);
        // createdAt là @CreatedDate + @Column(updatable = false): AuditingEntityListener ghi đè giá trị
        // đặt bằng setter lúc INSERT, và Hibernate không đưa cột này vào câu UPDATE nào. Muốn dựng dữ liệu
        // có mốc thời gian khác nhau (để kiểm phân trang keyset) thì phải đi vòng qua SQL thô.
        em.createNativeQuery("update public.\"Notification\" set \"createdAt\" = ?1 where id = ?2")
                .setParameter(1, createdAt).setParameter(2, saved.getId()).executeUpdate();
        em.clear();
        return notificationRepository.findById(saved.getId()).orElseThrow();
    }

    @Test
    void everyNewQueryActuallyRuns() {
        String user = newUser();
        String task = "task-1";
        LocalDateTime base = LocalDateTime.now().withNano(0);

        Notification unread1 = save(user, task, NotificationType.TASK_OVERDUE, false, false, base.minusMinutes(1), null);
        Notification unread2 = save(user, task, NotificationType.TASK_OVERDUE, false, false, base.minusMinutes(2), null);
        save(user, null, NotificationType.TASK_OVERDUE, true, false, base.minusMinutes(3), base);
        save(user, null, NotificationType.TASK_OVERDUE, true, true, base.minusMinutes(4), null);

        assertTrue(notificationRepository.existsByUserIdAndTaskIdAndType(user, task, NotificationType.TASK_OVERDUE));
        assertFalse(notificationRepository.existsByUserIdAndTaskIdAndType(user, "nope", NotificationType.TASK_OVERDUE));

        assertEquals(2, notificationRepository.countUnread(user));

        assertTrue(notificationRepository.findByIdAndUserId(unread1.getId(), user).isPresent());
        assertTrue(notificationRepository.findByIdAndUserId(unread1.getId(), "someone-else").isEmpty());

        List<Notification> page1 = notificationRepository.findFirstPage(user, PageRequest.of(0, 2));
        assertEquals(2, page1.size());
        assertEquals(unread1.getId(), page1.get(0).getId(), "sắp xếp createdAt desc");

        assertEquals(2, notificationRepository.findFirstPageUnread(user, PageRequest.of(0, 10)).size());

        Notification cursor = page1.get(1);
        List<Notification> page2 = notificationRepository.findPageAfterCursor(
                user, cursor.getCreatedAt(), cursor.getId(), PageRequest.of(0, 10));
        assertEquals(1, page2.size(), "trang 2 chỉ còn dòng đã đọc chưa lưu trữ");

        assertTrue(notificationRepository.findPageAfterCursorUnread(
                user, cursor.getCreatedAt(), cursor.getId(), PageRequest.of(0, 10)).isEmpty());

        // digest: 2 chưa gửi + 0 (dòng archived bị loại dù emailSentAt null)
        List<Notification> digest = notificationRepository.findUndeliveredForDigest(user, PageRequest.of(0, 50));
        assertEquals(2, digest.size());
        assertEquals(unread2.getId(), digest.get(0).getId(), "digest sắp xếp createdAt asc");

        // CAS: lần đầu thắng, lần hai thua (msg#14 / msg#15)
        LocalDateTime firstClaim = LocalDateTime.now();
        assertEquals(1, notificationRepository.claimForEmail(unread1.getId(), firstClaim));
        assertEquals(0, notificationRepository.claimForEmail(unread1.getId(), LocalDateTime.now()));

        // F12 Giai đoạn C — releaseEmailClaim. Gọi thật một lần ở đây theo đúng lý do file test này
        // tồn tại, và nó đã trả công ngay: bản đầu của method nhận thêm mốc vừa tuyển và so
        // `emailSentAt = :claimedAt`, câu đó KHÔNG BAO GIỜ khớp vì LocalDateTime.now() mang nano-giây
        // còn cột timestamp của Postgres chỉ giữ micro-giây. Compile sạch, cả suite xanh, lưới an toàn
        // im lặng không tồn tại — xem javadoc releaseEmailClaim.
        assertEquals(1, notificationRepository.releaseEmailClaim(unread1.getId()));
        assertEquals(0, notificationRepository.releaseEmailClaim(unread1.getId()),
                "nhả lần hai là no-op — emailSentAt đã null");
        assertEquals(1, notificationRepository.claimForEmail(unread1.getId(), firstClaim),
                "sau khi nhả, CAS lại thắng được — dòng không bị mất khỏi cả hai đường gửi");

        assertEquals(1, notificationRepository.markEmailDelivered(
                List.of(unread1.getId(), unread2.getId()), LocalDateTime.now()),
                "chỉ dòng còn emailSentAt null được đánh dấu");

        assertEquals(2, notificationRepository.markAllRead(user));
        assertEquals(0, notificationRepository.countUnread(user));

        assertEquals(1, notificationRepository.deleteAllArchived(user));

        // --- preference ---
        preferenceRepository.saveAndFlush(NotificationPreference.builder()
                .userId(user).emailEnabled(true).emailDigestMode(EmailDigestMode.HOURLY).build());
        String off = newUser();
        preferenceRepository.saveAndFlush(NotificationPreference.builder()
                .userId(off).emailEnabled(false).emailDigestMode(EmailDigestMode.HOURLY).build());

        assertTrue(preferenceRepository.findByUserId(user).isPresent());
        List<String> subs = preferenceRepository.findDigestSubscribers(EmailDigestMode.HOURLY)
                .stream().map(NotificationPreference::getUserId).toList();
        assertTrue(subs.contains(user));
        assertFalse(subs.contains(off), "msg#62: emailEnabled=false phải bị loại");

        // --- unsubscribe token ---
        String token = tokenUtil.mint(user);
        assertEquals(user, tokenUtil.verify(token).orElseThrow());
        assertTrue(tokenUtil.verify(token + "x").isEmpty());
        assertTrue(tokenUtil.verify(null).isEmpty());
    }
}
