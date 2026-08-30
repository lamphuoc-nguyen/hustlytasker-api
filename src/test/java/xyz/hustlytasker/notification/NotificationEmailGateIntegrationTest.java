package xyz.hustlytasker.notification;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F12 Giai đoạn D — {@code NotificationEmailGate}, bốn nhánh {@code alt} của msg#10-17, và bằng chứng
 * end-to-end rằng 5 chỗ retrofit (C-D1) THẬT SỰ đi qua cổng.
 *
 * <p><b>{@code EmailService} bị thay bằng mock, không phải {@code NoOpEmailServiceImpl}.</b> Bản NoOp chỉ
 * ghi log — "thư có được gửi hay không" là chính câu hỏi của file này, nên nó phải verify được. Mock cũng
 * làm lời gọi thành ĐỒNG BỘ: bản thật là {@code @Async}, và verify một lời gọi async là một cuộc đua.
 *
 * <p><b>{@code Clock} bị thay bằng mock</b> để giờ im lặng kiểm được mà không {@code Thread.sleep} và
 * không phụ thuộc lúc nào trong ngày CI chạy — F05 A9. Giai đoạn C ban đầu viết {@code LocalDateTime.now()}
 * trần; Giai đoạn D phát hiện và retrofit {@code Clock} vào cổng lẫn cron digest.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class NotificationEmailGateIntegrationTest {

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

    @Autowired private NotificationEmailGate gate;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private NotificationPreferenceRepository preferenceRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private EntityManager em;

    /** 12:00 giờ Việt Nam — ngoài mọi khoảng "ban đêm" mà các test dưới đây đặt. */
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    @BeforeEach
    void setUp() {
        fixClockAtLocalHour(12);
    }

    /**
     * {@code doReturn/doAnswer ... when(mock)}, KHÔNG phải {@code when(mock.call()).then...}.
     *
     * <p>Khác biệt không phải phong cách: dạng {@code when(clock.withZone(any()))} THỰC SỰ GỌI
     * {@code withZone(null)} trên mock để ghi lại lời gọi, và lời gọi đó kích hoạt answer đã stub từ lượt
     * trước — {@code Clock.fixed(instant, null)} ném {@code NullPointerException: zone}. Bẫy này chỉ lộ ra
     * ở những test gọi lại helper để ĐỔI giờ (giờ im lặng), tức đúng những test cần nó nhất.
     */
    private void fixClockAtLocalHour(int hour) {
        Instant instant = LocalDateTime.of(2026, 8, 30, hour, 30).atZone(VN).toInstant();
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(VN).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }

    // ============================================================ Bốn nhánh alt của msg#10-17

    @Test
    void withNoPreferenceRowAtAllTheEmailIsSent() {
        User me = newUser();
        Notification n = newNotification(me, NotificationType.TASK_ASSIGNED);

        assertTrue(gate.maybeSend(n));

        verify(emailService).sendNotificationEmail(eq(me.getEmail()), anyString(), anyString(), anyString());
        assertNotNull(reload(n).getEmailSentAt(), "gửi xong phải đóng dấu emailSentAt");
    }

    /** msg#11 — người dùng đã nói KHÔNG. */
    @Test
    void emailDisabledBlocksTheSendAndLeavesTheRowUnclaimed() {
        User me = newUser();
        savePreference(me, false, EmailDigestMode.REALTIME, null, null);
        Notification n = newNotification(me, NotificationType.TASK_ASSIGNED);

        assertFalse(gate.maybeSend(n));

        verify(emailService, never()).sendNotificationEmail(anyString(), anyString(), anyString(), anyString());
        assertNull(reload(n).getEmailSentAt(),
                "không gửi thì KHÔNG được tuyển — nếu tuyển, cron digest sẽ không bao giờ thấy dòng này nữa");
    }

    @Test
    void digestModeOffBlocksTheSend() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.OFF, null, null);

        assertFalse(gate.maybeSend(newNotification(me, NotificationType.TASK_ASSIGNED)));
        verify(emailService, never()).sendNotificationEmail(anyString(), anyString(), anyString(), anyString());
    }

    /** msg#12 — để dành cho cron digest. Dòng phải ở lại {@code emailSentAt = null} để cron còn nhặt được. */
    @Test
    void hourlyDigestModeDefersTheSendWithoutClaimingTheRow() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.HOURLY, null, null);
        Notification n = newNotification(me, NotificationType.TASK_ASSIGNED);

        assertFalse(gate.maybeSend(n));

        verify(emailService, never()).sendNotificationEmail(anyString(), anyString(), anyString(), anyString());
        assertNull(reload(n).getEmailSentAt(), "hoãn cho digest, không phải bỏ");
        assertTrue(notificationRepository.findUndeliveredForDigest(me.getId(),
                        org.springframework.data.domain.PageRequest.of(0, 50)).stream()
                        .anyMatch(row -> row.getId().equals(n.getId())),
                "cron digest phải còn thấy dòng này");
    }

    /** msg#13 — giờ im lặng. Đồng hồ đặt trong khoảng 22→7. */
    @Test
    void quietHoursDeferTheSend() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.REALTIME, 22, 7);
        fixClockAtLocalHour(23);

        Notification n = newNotification(me, NotificationType.TASK_ASSIGNED);
        assertFalse(gate.maybeSend(n));

        verify(emailService, never()).sendNotificationEmail(anyString(), anyString(), anyString(), anyString());
        assertNull(reload(n).getEmailSentAt());
    }

    @Test
    void outsideQuietHoursTheSameConfigurationSends() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.REALTIME, 22, 7);
        fixClockAtLocalHour(12);

        assertTrue(gate.maybeSend(newNotification(me, NotificationType.TASK_ASSIGNED)));
        verify(emailService).sendNotificationEmail(eq(me.getEmail()), anyString(), anyString(), anyString());
    }

    /** msg#14/#15 — CAS. Lượt thứ hai trên cùng một dòng là no-op im lặng, không phải lỗi. */
    @Test
    void aSecondAttemptOnTheSameRowIsSkippedInsteadOfSendingTwice() {
        User me = newUser();
        Notification n = newNotification(me, NotificationType.TASK_ASSIGNED);

        assertTrue(gate.maybeSend(n));
        assertFalse(gate.maybeSend(n), "msg#15 SKIP tránh gửi trùng");

        verify(emailService, org.mockito.Mockito.times(1))
                .sendNotificationEmail(anyString(), anyString(), anyString(), anyString());
    }

    /**
     * Nhánh "không resolve được email" của cổng (msg#9-10) là PHÒNG THỦ, không phải một trạng thái đạt tới
     * được qua dữ liệu — và Giai đoạn D phát hiện điều đó bằng cách thử: bảng {@code Notification} có khoá
     * ngoại trên {@code userId}, nên chèn một dòng trỏ tới người không tồn tại bị Postgres từ chối thẳng
     * ({@code DataIntegrityViolationException}), chứ không đi tới được cổng.
     *
     * <p>Test này vì thế ghim CHÍNH cái ràng buộc đó thay vì ghim một nhánh không tới được. Nhánh phòng thủ
     * kia được giữ lại trong code (nó vẫn đúng nếu một ngày FK bị nới, hoặc nếu ai đó gọi cổng với một
     * {@code Notification} dựng tay), nhưng không có test nào giả vờ đã kiểm nó — ghi lại ở đây thay vì để
     * người sau tưởng nhánh đó có bao phủ.
     */
    @Test
    void theSchemaItselfPreventsANotificationFromOutlivingItsOwner() {
        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataIntegrityViolationException.class,
                () -> notificationRepository.saveAndFlush(Notification.builder()
                        .userId(UUID.randomUUID().toString()).type(NotificationType.TASK_ASSIGNED)
                        .title("mồ côi").body("chủ nhân không còn").build()));
    }

    // ============================================================ BYPASS_CONFIG (C-D2), qua cổng thật

    @Test
    void anOverdueNotificationCutsThroughBothDigestModeAndQuietHours() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.HOURLY, 22, 7);
        fixClockAtLocalHour(23);

        assertTrue(gate.maybeSend(newNotification(me, NotificationType.TASK_OVERDUE)),
                "TASK_OVERDUE vượt cả msg#12 lẫn msg#13");
        verify(emailService).sendNotificationEmail(eq(me.getEmail()), anyString(), anyString(), anyString());
    }

    @Test
    void anApproachingDeadlineNotificationAlsoCutsThrough() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.DAILY, 22, 7);
        fixClockAtLocalHour(2);

        assertTrue(gate.maybeSend(newNotification(me, NotificationType.TASK_DEADLINE_APPROACHING)));
        verify(emailService).sendNotificationEmail(eq(me.getEmail()), anyString(), anyString(), anyString());
    }

    /**
     * VẾ QUAN TRỌNG NHẤT của C-D2, và là vế dễ mất nhất khi ai đó "tối ưu" cổng: bypass vượt được cách GOM
     * thư, KHÔNG vượt được lời TỪ CHỐI. Một ngoại lệ khẩn cấp xuyên qua nút huỷ nhận chính là thứ khiến
     * người ta bấm "báo spam" thay vì bấm huỷ lần nữa.
     */
    @Test
    void noBypassCanOverrideAnExplicitUnsubscribe() {
        User me = newUser();
        savePreference(me, false, EmailDigestMode.REALTIME, null, null);

        assertFalse(gate.maybeSend(newNotification(me, NotificationType.TASK_OVERDUE)));
        assertFalse(gate.maybeSend(newNotification(me, NotificationType.TASK_DEADLINE_APPROACHING)));

        verify(emailService, never()).sendNotificationEmail(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void digestOffAlsoBeatsBypass() {
        User me = newUser();
        savePreference(me, true, EmailDigestMode.OFF, null, null);

        assertFalse(gate.maybeSend(newNotification(me, NotificationType.TASK_OVERDUE)));
        verify(emailService, never()).sendNotificationEmail(anyString(), anyString(), anyString(), anyString());
    }

    // ============================================================ Retrofit C-D1, end-to-end

    /**
     * Chỗ retrofit 1/5 ({@code TaskServiceImpl.sendAssignmentEvent}) qua ĐÚNG endpoint thật.
     *
     * <p>Vế này chứng minh điều dễ bị bỏ quên nhất: retrofit KHÔNG âm thầm đổi hành vi cho đại đa số người
     * dùng. Ai chưa từng mở trang cài đặt vẫn nhận thư giao task y như trước F12, và vẫn là ĐÚNG mẫu thư cũ
     * ({@code sendTaskAssignedEmail}), không phải mẫu thư chung của cổng.
     */
    @Test
    void assigningATaskStillEmailsTheEditorWhenNoPreferenceExists() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws);

        assignTask(f, task);

        verify(emailService).sendTaskAssignedEmail(eq(f.editor.getEmail()), eq(task.getTitle()), anyString());
    }

    /** Cùng chỗ retrofit, chiều ngược lại: đây là thứ mà trước F12 KHÔNG có. */
    @Test
    void assigningATaskSendsNoEmailWhenTheEditorTurnedEmailOff() throws Exception {
        Fixture f = newFixture();
        savePreference(f.editor, false, EmailDigestMode.REALTIME, null, null);
        Task task = newTask(f.ws);

        assignTask(f, task);

        verify(emailService, never()).sendTaskAssignedEmail(anyString(), anyString(), anyString());
        // Dòng trong chuông thì VẪN phải có — tắt email không phải là tắt thông báo.
        assertTrue(notificationRepository.findFirstPage(f.editor.getId(),
                        org.springframework.data.domain.PageRequest.of(0, 10)).stream()
                        .anyMatch(n -> n.getType() == NotificationType.TASK_ASSIGNED),
                "tắt EMAIL không được làm mất dòng thông báo trong chuông");
    }

    /** Chỗ retrofit 4/5 ({@code WorkspaceInvitationServiceImpl.notifyTarget}), cùng hai chiều. */
    @Test
    void invitingSomeoneRespectsTheirEmailPreference() throws Exception {
        Fixture f = newFixture();
        User target = newUser();
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(target.getId()).profileId(f.ws.getProfileId()).role(ProfileRole.USER).build());
        savePreference(target, false, EmailDigestMode.REALTIME, null, null);

        invite(f, target);

        verify(emailService, never())
                .sendWorkspaceInvitationEmail(anyString(), anyString(), anyString(), any());

        User target2 = newUser();
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(target2.getId()).profileId(f.ws.getProfileId()).role(ProfileRole.USER).build());

        invite(f, target2);

        verify(emailService).sendWorkspaceInvitationEmail(
                eq(target2.getEmail()), eq(f.ws.getName()), anyString(), any());
    }

    // ============================================================ helpers

    private record Fixture(Workspace ws, User admin, User editor) {
    }

    private Fixture newFixture() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        User admin = newUser();
        User editor = newUser();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        return new Fixture(ws, admin, editor);
    }

    private Task newTask(Workspace ws) {
        return taskRepository.saveAndFlush(Task.builder()
                .title("Task " + UUID.randomUUID()).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0).build());
    }

    private void assignTask(Fixture f, Task task) throws Exception {
        mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/assignee")
                        .with(csrf()).header("Authorization", bearerFor(f.admin))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("assigneeId", f.editor.getId(), "version", task.getVersion()))))
                .andExpect(status().isOk());
    }

    private void invite(Fixture f, User target) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/workspaces/" + f.ws.getId() + "/invitations")
                        .with(csrf()).header("Authorization", bearerFor(f.admin))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", target.getUsername(),
                                "role", "MEMBER",
                                "message", "vào team nhé"))))
                .andExpect(status().isOk());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser() {
        String username = "u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").displayName(username)
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private Notification newNotification(User owner, NotificationType type) {
        return notificationRepository.saveAndFlush(Notification.builder()
                .userId(owner.getId()).type(type)
                .title("tiêu đề").body("nội dung").build());
    }

    private void savePreference(User user, boolean emailEnabled, String mode, Integer start, Integer end) {
        preferenceRepository.saveAndFlush(NotificationPreference.builder()
                .userId(user.getId()).emailEnabled(emailEnabled).emailDigestMode(mode)
                .quietHoursStart(start).quietHoursEnd(end).build());
    }

    private Notification reload(Notification n) {
        em.clear();
        return notificationRepository.findById(n.getId()).orElseThrow();
    }
}
