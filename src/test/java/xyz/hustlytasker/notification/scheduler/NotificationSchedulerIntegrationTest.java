// Cùng package với NotificationDigestScheduler: sendDigest(mode) là package-private có chủ đích
// (sendDigestEmails() chỉ chạy nhánh DAILY khi giờ UTC = 1, nên gọi qua cửa đó thì không ghim được
// từng chế độ một cách tất định). Xem javadoc method đó.
package xyz.hustlytasker.notification.scheduler;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scheduler.TaskDeadlineScheduler;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * F12 Giai đoạn D — hai cron: {@link TaskDeadlineScheduler} (cụm 1, msg#4-9) và
 * {@link NotificationDigestScheduler} (cụm 4, msg#58-68).
 *
 * <p><b>{@code digest-batch-size = 2}</b> thay vì 50 của prod: trần lô là hành vi PHẢI kiểm (msg#64), và
 * kiểm nó ở mức 50 nghĩa là dựng 51 dòng cho mỗi lượt chạy. Con số nhỏ kiểm đúng cùng một nhánh code.
 *
 * <p><b>Mỗi test dựng assignee riêng</b> vì cả hai cron quét TOÀN hệ thống (không có "workspace hiện tại"
 * nào để lọc — xem {@code TaskDeadlineSweepRepository}); assert theo
 * dữ liệu của chính user đó là cách duy nhất để một test không thấy rác của test khác.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
@TestPropertySource(properties = "app.notification.digest-batch-size=2")
class NotificationSchedulerIntegrationTest {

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
    @MockitoBean private EmailService emailService;
    @MockitoBean private Clock clock;

    @Autowired private TaskDeadlineScheduler deadlineScheduler;
    @Autowired private NotificationDigestScheduler digestScheduler;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private NotificationPreferenceRepository preferenceRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private EntityManager em;

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    @BeforeEach
    void setUp() {
        fixClockAt(LocalDateTime.of(2026, 8, 30, 12, 30).atZone(VN).toInstant());
    }

    /** Xem javadoc cùng tên ở {@code NotificationEmailGateIntegrationTest} về vì sao là {@code doReturn}. */
    private void fixClockAt(Instant instant) {
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(VN).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }

    // ==================================================== Cron hạn chót (cụm 1)
    //
    // Status automation v2 W2: the deadline sweep reads "now" from the Clock (fixed above at 12:30 VN), so the deadlines here
    // are built from that same instant, and the two scheduled entry points are called as the scheduler would: the hourly
    // overdue sweep and the 5-minute reminder sweep (24h + 1h). Its own rules are pinned in TaskDeadlineSchedulerIntegrationTest.

    /** The fixed clock's wall time — what {@code LocalDateTime.now(clock)} returns in the scheduler. */
    private static final LocalDateTime CLOCK_NOW = LocalDateTime.of(2026, 8, 30, 12, 30);

    /**
     * msg#5-6 — DEDUP: "sắp tới hạn" has no status transition to ride on, so without a once-guard every 5-minute run would
     * add a notice. Since W2 the guard is a claim per (task, editor, deadline) in "TaskDeadlineMark", not a lookup of
     * Notification rows (which their owner can hard-delete).
     */
    @Test
    void anApproachingDeadlineNotifiesExactlyOnceAcrossRepeatedScans() {
        User editor = newUser();
        Task task = newTask(editor, TaskStatusCatalog.IN_PROGRESS, CLOCK_NOW.plusHours(2));

        deadlineScheduler.sendDeadlineReminders();
        deadlineScheduler.sendDeadlineReminders();
        deadlineScheduler.sendDeadlineReminders();

        assertEquals(1, countOf(editor, NotificationType.TASK_DEADLINE_APPROACHING),
                "ba lượt quét phải cho ĐÚNG một thông báo — đây là cái dedup của msg#5-6");
        assertTrue(notificationRepository.existsByUserIdAndTaskIdAndType(
                editor.getId(), task.getId(), NotificationType.TASK_DEADLINE_APPROACHING));
    }

    /** Nhánh mới phải đi qua cổng email, không chỉ ghi một dòng vào chuông (msg#7-9). */
    @Test
    void anApproachingDeadlineAlsoGoesThroughTheEmailGate() {
        User editor = newUser();
        newTask(editor, TaskStatusCatalog.IN_PROGRESS, CLOCK_NOW.plusHours(2));

        deadlineScheduler.sendDeadlineReminders();

        verify(emailService).sendNotificationEmail(eq(editor.getEmail()), anyString(), anyString(), anyString());
    }

    /** W2: the 1h reminder has its own type, and is emailed like the 24h one (bypass of digest + quiet hours). */
    @Test
    void theOneHourReminderIsItsOwnTypeAndIsEmailedToo() {
        User editor = newUser();
        newTask(editor, TaskStatusCatalog.IN_PROGRESS, CLOCK_NOW.plusMinutes(40));

        deadlineScheduler.sendDeadlineReminders();

        assertEquals(1, countOf(editor, NotificationType.TASK_DEADLINE_IMMINENT));
        assertEquals(0, countOf(editor, NotificationType.TASK_DEADLINE_APPROACHING), "inside the last hour: only the 1h one");
        verify(emailService).sendNotificationEmail(eq(editor.getEmail()), anyString(), anyString(), anyString());
    }

    /** Ngưỡng 24 giờ: xa hơn thế thì chưa phải "sắp tới hạn". */
    @Test
    void aDeadlineBeyondTheWindowIsNotAnnouncedYet() {
        User editor = newUser();
        newTask(editor, TaskStatusCatalog.IN_PROGRESS, CLOCK_NOW.plusDays(5));

        deadlineScheduler.sendDeadlineReminders();

        assertEquals(0, countOf(editor, NotificationType.TASK_DEADLINE_APPROACHING));
    }

    /**
     * Không có assignee thì không có ai để nhắc. Khác nhánh TASK_STARTED/TASK_DELIVERED của F05 A3 (báo cho
     * admin khi thiếu {@code assignedById}): ở đó người nhận là người GIAO việc, ở đây người nhận đúng là
     * người PHẢI làm — không có ai thay thế hợp lý.
     */
    @Test
    void anUnassignedTaskNearItsDeadlineNotifiesNobody() {
        Task task = newTask(null, TaskStatusCatalog.IN_PROGRESS, CLOCK_NOW.plusHours(2));

        deadlineScheduler.sendDeadlineReminders();
        deadlineScheduler.checkOverdueTasks();

        assertTrue(notificationRepository.findAll().stream()
                        .noneMatch(n -> task.getId().equals(n.getTaskId())),
                "không assignee thì không sinh thông báo nào cho task này");
    }

    /** Hành vi F04 E5 cũ phải còn nguyên — đánh Quá hạn và báo editor (W2 thêm quản lý, ở đây workspace không có ai). */
    @Test
    void anOverdueTaskStillFlipsStatusAndStillNotifiesTheEditor() {
        User editor = newUser();
        Task task = newTask(editor, TaskStatusCatalog.IN_PROGRESS, CLOCK_NOW.minusHours(1));

        deadlineScheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.OVERDUE,
                taskRepository.findById(task.getId()).orElseThrow().getStatus());
        assertEquals(1, countOf(editor, NotificationType.TASK_OVERDUE));
        // F12 thêm: taskId được điền, nên chuông mở đúng task.
        assertTrue(notificationRepository.findAll().stream()
                .anyMatch(n -> n.getType() == NotificationType.TASK_OVERDUE
                        && task.getId().equals(n.getTaskId())));
    }

    /**
     * Một task đã quá hạn không nhận thêm "sắp tới hạn": cửa sổ nhắc chỉ gồm hạn còn ở phía trước (due &gt; now), nên hai
     * lá thư mâu thuẫn không thể đi cùng nhau, bất kể hai lượt quét chạy theo thứ tự nào.
     */
    @Test
    void aTaskThatJustWentOverdueDoesNotAlsoGetAnApproachingNotice() {
        User editor = newUser();
        newTask(editor, TaskStatusCatalog.IN_PROGRESS, CLOCK_NOW.minusMinutes(5));

        deadlineScheduler.sendDeadlineReminders();
        deadlineScheduler.checkOverdueTasks();

        assertEquals(1, countOf(editor, NotificationType.TASK_OVERDUE));
        assertEquals(0, countOf(editor, NotificationType.TASK_DEADLINE_APPROACHING));
        assertEquals(0, countOf(editor, NotificationType.TASK_DEADLINE_IMMINENT));
    }

    // ==================================================== Cron digest (cụm 4)

    @Test
    void anHourlySubscriberGetsOneDigestListingEveryUndeliveredNotification() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.HOURLY, null, null);
        Notification a = newNotification(me, "việc A");
        Notification b = newNotification(me, "việc B");

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> lines = ArgumentCaptor.forClass(List.class);
        verify(emailService).sendNotificationDigestEmail(
                eq(me.getEmail()), eq(EmailDigestMode.HOURLY), lines.capture(), anyString());
        assertEquals(2, lines.getValue().size());
        assertTrue(lines.getValue().get(0).contains("việc A"), "digest kể chuyện theo thứ tự xảy ra");

        assertNotNull(reload(a).getEmailSentAt());
        assertNotNull(reload(b).getEmailSentAt());
    }

    /** msg#63 — giờ im lặng thì HOÃN, không phải bỏ: {@code emailSentAt} phải còn null cho lượt sau. */
    @Test
    void quietHoursDeferTheDigestWithoutConsumingTheRows() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.HOURLY, 22, 7);
        Notification n = newNotification(me, "để dành");
        fixClockAt(LocalDateTime.of(2026, 8, 30, 23, 30).atZone(VN).toInstant());

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);

        verify(emailService, never()).sendNotificationDigestEmail(anyString(), anyString(), any(), anyString());
        assertNull(reload(n).getEmailSentAt(), "hoãn, không phải bỏ — lượt sau phải còn nhặt được");
    }

    /**
     * msg#62 — người đã bấm link huỷ nhận ({@code emailEnabled = false}) KHÔNG được nhận digest, dù
     * {@code emailDigestMode} của họ vẫn còn ghi HOURLY. Đây là chỗ duy nhất hai luồng vốn tách biệt
     * (huỷ nhận và digest) dính vào nhau.
     */
    @Test
    void anUnsubscribedUserIsExcludedEvenThoughTheirDigestModeStillSaysHourly() {
        User me = newUser();
        savePreference(me, false, EmailDigestMode.HOURLY, null, null);
        Notification n = newNotification(me, "không được gửi");

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);

        verify(emailService, never()).sendNotificationDigestEmail(anyString(), anyString(), any(), anyString());
        assertNull(reload(n).getEmailSentAt());
    }

    /** msg#64 — trần lô. Phần vượt trần bị đẩy sang lượt sau, KHÔNG mất. */
    @Test
    void theBatchCapDefersTheOverflowToTheNextRunInsteadOfDroppingIt() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.HOURLY, null, null);
        Notification first = newNotification(me, "1");
        Notification second = newNotification(me, "2");
        Notification third = newNotification(me, "3");
        backdate(first, LocalDateTime.now().minusMinutes(30));
        backdate(second, LocalDateTime.now().minusMinutes(20));
        backdate(third, LocalDateTime.now().minusMinutes(10));

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);

        assertNotNull(reload(first).getEmailSentAt());
        assertNotNull(reload(second).getEmailSentAt());
        assertNull(reload(third).getEmailSentAt(),
                "dòng MỚI nhất là dòng bị đẩy sang lượt sau — digest lấy CŨ trước");

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);
        assertNotNull(reload(third).getEmailSentAt(), "lượt sau phải nhặt nốt phần dư");
    }

    @Test
    void aRowAlreadyDeliveredIsNeverIncludedTwice() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.HOURLY, null, null);
        newNotification(me, "chỉ một lần");

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);
        digestScheduler.sendDigest(EmailDigestMode.HOURLY);

        verify(emailService, org.mockito.Mockito.times(1))
                .sendNotificationDigestEmail(eq(me.getEmail()), anyString(), any(), anyString());
    }

    @Test
    void hourlyAndDailySubscribersAreNeverMixed() {
        User hourly = newUser();
        User daily = newUser();
        savePreference(hourly, true, EmailDigestMode.HOURLY, null, null);
        savePreference(daily, true, EmailDigestMode.DAILY, null, null);
        newNotification(hourly, "theo giờ");
        newNotification(daily, "theo ngày");

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);

        verify(emailService).sendNotificationDigestEmail(
                eq(hourly.getEmail()), eq(EmailDigestMode.HOURLY), any(), anyString());
        verify(emailService, never()).sendNotificationDigestEmail(
                eq(daily.getEmail()), anyString(), any(), anyString());
    }

    /** msg#61 — "và DAILY nếu UTC hour = 1". 01:00 UTC = 08:00 giờ VN, đầu giờ làm việc. */
    @Test
    void theDailyDigestRunsOnlyAtUtcHourOne() {
        User daily = newUser();
        savePreference(daily, true, EmailDigestMode.DAILY, null, null);
        newNotification(daily, "bản ngày");

        fixClockAt(LocalDateTime.of(2026, 8, 30, 5, 5).toInstant(ZoneOffset.UTC));
        digestScheduler.sendDigestEmails();
        verify(emailService, never()).sendNotificationDigestEmail(
                eq(daily.getEmail()), anyString(), any(), anyString());

        fixClockAt(LocalDateTime.of(2026, 8, 30, 1, 5).toInstant(ZoneOffset.UTC));
        digestScheduler.sendDigestEmails();
        verify(emailService).sendNotificationDigestEmail(
                eq(daily.getEmail()), eq(EmailDigestMode.DAILY), any(), anyString());
    }

    /**
     * C-D3 — cửa sổ gửi trùng của digest là một ĐÁNH ĐỔI ĐÃ CÂN, không phải một lỗi chưa biết. Test này
     * ghim vế mà đánh đổi đó VẪN bảo vệ: một dòng đã được đường realtime tuyển và gửi thì không bị digest
     * gửi lại, và mốc thời gian THẬT của lần gửi đầu không bị ghi đè.
     */
    @Test
    void aRowAlreadyClaimedByTheRealtimePathIsNotResentByTheDigest() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.HOURLY, null, null);
        Notification n = newNotification(me, "realtime đã gửi");
        LocalDateTime realtimeSentAt = LocalDateTime.now().minusMinutes(7).withNano(0);
        notificationRepository.claimForEmail(n.getId(), realtimeSentAt);

        digestScheduler.sendDigest(EmailDigestMode.HOURLY);

        verify(emailService, never()).sendNotificationDigestEmail(anyString(), anyString(), any(), anyString());
        assertEquals(realtimeSentAt, reload(n).getEmailSentAt(),
                "mốc của lần gửi đầu không được ghi đè bằng mốc muộn hơn");
    }

    // ==================================================== helpers

    private User newUser() {
        String username = "u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").displayName(username)
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private Task newTask(User assignee, String status, LocalDateTime deadline) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        // The 24h/1h reminders and the overdue sweep run under C3, off by default since V70 (owner decision 2026-10-04).
        AutomationSwitchesFixture.coreOn(workspaceSettingsRepository, ws.getId());
        return taskRepository.saveAndFlush(Task.builder()
                .title("Task " + UUID.randomUUID()).workspaceId(ws.getId()).profileId(profile.getId())
                .assigneeId(assignee == null ? null : assignee.getId())
                .status(status).deadline(deadline).isArchived(false).version(0).build());
    }

    private Notification newNotification(User owner, String title) {
        return notificationRepository.saveAndFlush(Notification.builder()
                .userId(owner.getId()).type(NotificationType.TASK_ASSIGNED)
                .title(title).body("nội dung " + title).build());
    }

    private void savePreference(User user, boolean emailEnabled, String mode, Integer start, Integer end) {
        preferenceRepository.saveAndFlush(NotificationPreference.builder()
                .userId(user.getId()).emailEnabled(emailEnabled).emailDigestMode(mode)
                .quietHoursStart(start).quietHoursEnd(end).build());
    }

    /** {@code createdAt} là {@code @CreatedDate} + {@code updatable = false} — chỉ SQL thô đặt được. */
    private void backdate(Notification n, LocalDateTime createdAt) {
        transactionTemplate.executeWithoutResult(status ->
                em.createNativeQuery("update public.\"Notification\" set \"createdAt\" = ?1 where id = ?2")
                        .setParameter(1, createdAt).setParameter(2, n.getId()).executeUpdate());
    }

    private long countOf(User user, NotificationType type) {
        return notificationRepository.findAll().stream()
                .filter(n -> n.getUserId().equals(user.getId()) && n.getType() == type)
                .count();
    }

    private Notification reload(Notification n) {
        em.clear();
        return notificationRepository.findById(n.getId()).orElseThrow();
    }
}
