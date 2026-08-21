package xyz.hustlytasker.task;

import tools.jackson.databind.ObjectMapper;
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
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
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

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F05 F4: cửa sổ 10 phút của {@code returnTask} (E1) — bắt buộc dùng đồng hồ tiêm được
 * ({@link Clock}, A9), không {@code Thread.sleep}. 3 case, không phải 2: biên trong hạn (9m59s), biên
 * quá hạn (10m01s), và trục thứ hai dễ bị bỏ sót — {@code claimSource=ADMIN} vẫn có {@code claimedAt}
 * (C1 luôn set) nhưng KHÔNG được return dù còn trong hạn (A5).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskMarketplaceReturnWindowIntegrationTest {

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

    // A9: thay bean Clock.systemDefaultZone() thật bằng 1 mốc cố định — test không phụ thuộc đồng hồ
    // hệ thống, không flaky trên CI chậm.
    @MockitoBean
    private Clock clock;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ObjectMapper objectMapper;

    private static final LocalDateTime FIXED_NOW = LocalDateTime.of(2026, 8, 21, 12, 0, 0);

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(FIXED_NOW.atZone(ZoneId.systemDefault()).toInstant());
        when(clock.getZone()).thenReturn(ZoneId.systemDefault());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private Workspace newOpenWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    private Task claimedTask(Workspace ws, User editor, ClaimSource source, LocalDateTime claimedAt) {
        return taskRepository.save(Task.builder()
                .title("Return window task").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(editor.getId())
                .claimSource(source).claimedAt(claimedAt).isArchived(false).version(0).build());
    }

    @Test
    void returningWithinNineMinutesFiftyNineSecondsSucceeds() throws Exception {
        Workspace ws = newOpenWorkspace();
        User editor = newUser("f4_within_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        Task task = claimedTask(ws, editor, ClaimSource.MARKET, FIXED_NOW.minusMinutes(9).minusSeconds(59));

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/return")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").doesNotExist())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.WAITING_FOR_ASSIGN));
    }

    @Test
    void returningAfterTenMinutesOneSecondIsRejected() throws Exception {
        Workspace ws = newOpenWorkspace();
        User editor = newUser("f4_expired_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        Task task = claimedTask(ws, editor, ClaimSource.MARKET, FIXED_NOW.minusMinutes(10).minusSeconds(1));

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/return")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1142));
    }

    /**
     * A5: task do admin giao (C1, claimSource=ADMIN) cũng có claimedAt nhưng KHÔNG thể trả về phiên
     * chợ dù còn trong hạn — trục "nguồn claim" phải được kiểm tách biệt với trục "thời gian".
     */
    @Test
    void returningAnAdminAssignedTaskIsRejectedRegardlessOfWindow() throws Exception {
        Workspace ws = newOpenWorkspace();
        User editor = newUser("f4_adminsrc_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        Task task = claimedTask(ws, editor, ClaimSource.ADMIN, FIXED_NOW.minusMinutes(5));

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/return")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1141));
    }
}
