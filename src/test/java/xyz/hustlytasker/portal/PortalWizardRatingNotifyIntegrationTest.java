package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.repository.RatingRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F09 Giai đoạn D — wizard gửi yêu cầu (D1), chấm sao (D2), OTP notifyEmail* (D3).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalWizardRatingNotifyIntegrationTest {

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

    /** EmailService bị mock TOÀN BỘ — cách duy nhất đọc được mã PIN thật (cùng khuôn GuestSubscriptionIntegrationTest). */
    @MockitoBean
    private EmailService emailService;

    @Autowired private MockMvc mockMvc;
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private RatingRepository ratingRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JdbcTemplate jdbc;

    private static final String BASE = "/api/v1/portal/share/";

    /** Mỗi lời gọi một IP khác, không ngẫu nhiên — bốc trùng IP mà test rate limit đã đốt cạn là đỏ giả 429 (`OPEN_ITEMS` N37). */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "203.0." + (113 + n / 250) + "." + (1 + n % 250);
    }

    private Integer newClient(String profileId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private String newLink(Integer clientId, String profileId) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId)
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    private record Fixture(Profile profile, Workspace workspace, Integer client, String token) {
    }

    private Fixture newFixture() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId());
        return new Fixture(profile, ws, client, token);
    }

    // ================================================================================ D1

    @Test
    void submittingAClientRequestCreatesANewRowAndNotifiesProfileAdmins() throws Exception {
        Fixture f = newFixture();
        User admin = userRepository.save(User.builder()
                .username("admin_" + UUID.randomUUID()).email("admin_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(f.profile().getId()).role(ProfileRole.OWNER).build());

        mockMvc.perform(post(BASE + f.token() + "/requests")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceId\":\"" + f.workspace().getId() + "\","
                                + "\"title\":\"Cắt thêm 1 bản social\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.requestId").isNotEmpty());

        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM \"ClientTaskRequest\" WHERE \"workspaceId\" = ? AND status = 'NEW'",
                Long.class, f.workspace().getId());
        assertEquals(1L, count);

        boolean notified = notificationRepository.findAll().stream()
                .anyMatch(n -> n.getUserId().equals(admin.getId()) && n.getType() == NotificationType.TASK_CLIENT_SUBMITTED);
        assertTrue(notified, "OWNER của profile phải nhận TASK_CLIENT_SUBMITTED");
    }

    @Test
    void submittingWithAWorkspaceOutsideScopeIsRejected() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(post(BASE + f.token() + "/requests")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceId\":\"" + UUID.randomUUID() + "\",\"title\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1180));
    }

    @Test
    void submittingWithABrandOutsideScopeIsRejected() throws Exception {
        Fixture f = newFixture();
        // brand có thật nhưng thuộc PROFILE khác — không phải sub-client của root.
        Profile otherProfile = profileRepository.save(Profile.builder().name("OtherP_" + UUID.randomUUID()).build());
        Integer foreignClient = newClient(otherProfile.getId());

        mockMvc.perform(post(BASE + f.token() + "/requests")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceId\":\"" + f.workspace().getId() + "\","
                                + "\"clientId\":" + foreignClient + ",\"title\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1180));
    }

    // ================================================================================ D2

    @Test
    void ratingAnApprovedTaskSucceedsAndCannotBeRepeated() throws Exception {
        Fixture f = newFixture();
        User assignee = userRepository.save(User.builder()
                .username("editor_" + UUID.randomUUID()).email("editor_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        Task task = taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.COMPLETED)
                .clientReview("APPROVED")
                .assigneeId(assignee.getId())
                .workspaceId(f.workspace().getId())
                .clientId(f.client())
                .build());

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/rating")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"creativeQuality\":5,\"responsiveness\":4,\"communication\":5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true));

        assertEquals(1, ratingRepository.findAll().stream().filter(r -> r.getTaskId().equals(task.getId())).count());

        // Lần thứ hai — one-shot, phải bị chặn ở tầng service chứ không phải 500 do UNIQUE nổ.
        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/rating")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"creativeQuality\":3,\"responsiveness\":3,\"communication\":3}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1179));
    }

    @Test
    void ratingATaskThatWasNeverApprovedIsRejected() throws Exception {
        Fixture f = newFixture();
        Task task = taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A5)
                .workspaceId(f.workspace().getId())
                .clientId(f.client())
                .assigneeId(userRepository.save(User.builder()
                        .username("editor2_" + UUID.randomUUID()).email("editor2_" + UUID.randomUUID() + "@example.com")
                        .role(UserRole.USER).sessionVersion(0).build()).getId())
                .build());

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/rating")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"creativeQuality\":5,\"responsiveness\":4,\"communication\":5}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1178));
    }

    // ================================================================================ D3

    @Test
    void requestingThenVerifyingTheNotifyPinSubscribesTheEmail() throws Exception {
        Fixture f = newFixture();
        String email = "client_" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post(BASE + f.token() + "/notify/request-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());

        ArgumentCaptor<String> pinCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService, times(1)).sendPortalNotifyPin(eq(email), pinCaptor.capture(), any(), any());
        String pin = pinCaptor.getValue();

        mockMvc.perform(post(BASE + f.token() + "/notify/verify-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + pin + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("VERIFIED"));

        ClientShareLink link = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(f.token())).orElseThrow();
        assertEquals(email, link.getNotifyEmail());
        assertNotNull(link.getNotifyEmailVerifiedAt());
        assertNotNull(link.getNotifyEmailUnsubToken());
    }

    @Test
    void verifyingWithTheWrongCodeIsRejectedAndRepeatedGuessesEventuallyLockOut() throws Exception {
        Fixture f = newFixture();
        String email = "client_" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post(BASE + f.token() + "/notify/request-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post(BASE + f.token() + "/notify/verify-pin")
                            .header("X-Forwarded-For", isolatedIp())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"000000\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(1182));
        }

        // Lần thứ 6 — đã chạm trần Redis (5 lần), dù mã vẫn sai.
        mockMvc.perform(post(BASE + f.token() + "/notify/verify-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(1183));
    }

    /**
     * OC A3 (OPEN_ITEMS N47-3): bộ đếm chỉ tăng ở nhánh SAI mã ⇒ trước bản vá, mã ĐÚNG sau khi đã chạm trần vẫn
     * {@code VERIFIED} — trần 5 lần chỉ chặn được việc báo "sai", không chặn được việc đoán trúng.
     */
    @Test
    void theCorrectPinIsAlsoRefusedOnceTheAttemptCapIsReached() throws Exception {
        Fixture f = newFixture();
        String email = "client_" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post(BASE + f.token() + "/notify/request-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());
        ArgumentCaptor<String> pinCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService, times(1)).sendPortalNotifyPin(eq(email), pinCaptor.capture(), any(), any());
        String pin = pinCaptor.getValue();
        String wrong = String.format("%06d", (Integer.parseInt(pin) + 1) % 1_000_000);

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post(BASE + f.token() + "/notify/verify-pin")
                            .header("X-Forwarded-For", isolatedIp())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"" + wrong + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(1182));
        }

        mockMvc.perform(post(BASE + f.token() + "/notify/verify-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + pin + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(1183));

        ClientShareLink link = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(f.token())).orElseThrow();
        assertNull(link.getNotifyEmailVerifiedAt(), "đã khoá thì mã đúng cũng không được xác minh");
    }

    @Test
    void unsubscribingIsIdempotentAndPreviewNeverActsAsASideEffect() throws Exception {
        Fixture f = newFixture();
        String email = "client_" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post(BASE + f.token() + "/notify/request-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"));
        ArgumentCaptor<String> pinCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPortalNotifyPin(eq(email), pinCaptor.capture(), any(), any());
        mockMvc.perform(post(BASE + f.token() + "/notify/verify-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + pinCaptor.getValue() + "\"}"));

        ClientShareLink link = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(f.token())).orElseThrow();
        String unsubToken = link.getNotifyEmailUnsubToken();

        // Preview không đổi gì.
        mockMvc.perform(get(BASE + "notify/unsubscribe").param("token", unsubToken)
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.alreadyUnsubscribed").value(false));

        ClientShareLink stillSubscribed = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(f.token())).orElseThrow();
        assertNotNull(stillSubscribed.getNotifyEmailVerifiedAt(), "GET không được có tác dụng phụ");

        mockMvc.perform(post(BASE + "notify/unsubscribe")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + unsubToken + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNSUBSCRIBED"));

        // Bấm lại lần nữa vẫn 200, không phải lỗi.
        mockMvc.perform(post(BASE + "notify/unsubscribe")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + unsubToken + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNSUBSCRIBED"));
    }

    // ================================================================================ OC F1 (BG6)

    /** OC F1 (BG6): mã xác minh của cổng khách mang thương hiệu agency sở hữu link, giấu dấu trước mốc thu phí. */
    @Test
    void theNotifyPinMailCarriesTheBrandOfTheAgencyThatOwnsThePortal() throws Exception {
        Fixture f = newFixture();
        String email = "client_" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post(BASE + f.token() + "/notify/request-pin")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());

        verify(emailService).sendPortalNotifyPin(eq(email), anyString(), any(),
                eq(new xyz.hustlytasker.auth.service.MailBrand(f.profile().getName(), true)));
    }
}
