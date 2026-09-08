package xyz.hustlytasker.availability;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import xyz.hustlytasker.availability.entity.ScheduleException;
import xyz.hustlytasker.availability.entity.ScheduleExceptionType;
import xyz.hustlytasker.availability.repository.ScheduleExceptionRepository;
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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PROMPT_P_REMAINING.md MỤC 1 — {@code isAvailable} chỉ có unit test Mockito trước lượt này (không
 * FK, không kiểu enum thật của Postgres cho {@code ScheduleException.type}
 * {@code @JdbcTypeCode(SqlTypes.NAMED_ENUM)}). Lớp này lái đúng luồng sản phẩm — {@code POST
 * .../tasks} với {@code assigneeId} — qua database thật, để chứng minh luật đã chốt (BLOCK chỉ ăn
 * đúng khung giờ của nó, không phải cả ngày) thật sự đứng vững ngoài Mockito.
 *
 * <p>Tiêu chí nghiệm thu của chính MỤC 1: "tạo/giao task cho người có BLOCK 09:00–10:00 vẫn phải
 * giao được task deadline 15:00" — {@link #assigneeWithBlockOutsideDeadlineWindow_taskStillCreated()}
 * là bản tự động của đúng câu đó.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AvailabilityGatesTaskCreationIntegrationTest {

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

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ScheduleExceptionRepository scheduleExceptionRepository;

    // ClockConfig dùng Clock.systemDefaultZone(), không phải một zone cố định của dự án — đọc đúng
    // zone thật của máy chạy test thay vì hardcode "Asia/Ho_Chi_Minh", nếu không test tự flake trên
    // máy/CI ở múi giờ khác.
    private final String systemZone = ZoneId.systemDefault().getId();

    private Workspace newWorkspace(String prefix) {
        Profile profile = profileRepository.save(
                Profile.builder().name(prefix + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(prefix + "_ws_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
    }

    private User newMember(Workspace ws, String prefix, WorkspaceRole role) {
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private void seedException(Workspace ws, User assignee, ScheduleExceptionType type,
                                String startTime, String endTime, java.time.LocalDateTime date) {
        ScheduleException ex = new ScheduleException();
        ex.setId(UUID.randomUUID().toString());
        ex.setWorkspaceId(ws.getId());
        ex.setUserId(assignee.getId());
        ex.setProfileId(ws.getProfileId());
        ex.setDate(date);
        ex.setStartTime(startTime);
        ex.setEndTime(endTime);
        ex.setType(type);
        ex.setTimezone(systemZone);
        scheduleExceptionRepository.save(ex);
    }

    private String createTaskBody(String assigneeId, java.time.LocalDateTime deadline) {
        return "{\"title\":\"Task cần assignee rảnh\",\"assigneeId\":\"" + assigneeId
                + "\",\"deadline\":\"" + deadline + "\"}";
    }

    @Test
    void assigneeWithBlockOutsideDeadlineWindow_taskStillCreated() throws Exception {
        Workspace ws = newWorkspace("gate_block_outside");
        User admin = newMember(ws, "admin", WorkspaceRole.ADMIN);
        User assignee = newMember(ws, "assignee", WorkspaceRole.MEMBER);
        java.time.LocalDateTime deadline = LocalDate.now().plusDays(1).atTime(15, 0);

        // BLOCK 09:00-10:00 cùng ngày — theo luật cũ ("Simplified") sẽ khoá CẢ NGÀY và task này bị
        // từ chối; theo luật đã chốt thì BLOCK chỉ ăn đúng khung giờ của nó.
        seedException(ws, assignee, ScheduleExceptionType.BLOCK, "09:00", "10:00", deadline.toLocalDate().atStartOfDay());

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(assignee.getId(), deadline)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value(assignee.getId()));
    }

    @Test
    void assigneeWithBlockCoveringDeadlineWindow_taskRejectedWithAssigneeUnavailable() throws Exception {
        Workspace ws = newWorkspace("gate_block_covering");
        User admin = newMember(ws, "admin", WorkspaceRole.ADMIN);
        User assignee = newMember(ws, "assignee", WorkspaceRole.MEMBER);
        java.time.LocalDateTime deadline = LocalDate.now().plusDays(1).atTime(15, 0);

        // BLOCK 14:00-16:00 ăn đúng khung giờ deadline 15:00 — phải từ chối.
        seedException(ws, assignee, ScheduleExceptionType.BLOCK, "14:00", "16:00", deadline.toLocalDate().atStartOfDay());

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(assignee.getId(), deadline)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1256));
    }

    @Test
    void assigneeWithNoScheduleConfiguredAtAll_defaultsAvailable_taskCreated() throws Exception {
        Workspace ws = newWorkspace("gate_no_schedule");
        User admin = newMember(ws, "admin", WorkspaceRole.ADMIN);
        User assignee = newMember(ws, "assignee", WorkspaceRole.MEMBER);
        java.time.LocalDateTime deadline = LocalDate.now().plusDays(1).atTime(15, 0);

        // Không seed ScheduleRule/ScheduleException nào — findByWorkspaceIdAndUserId phải thật sự
        // trả về rỗng từ Postgres (không phải một mock được stub sẵn) để chứng minh nhánh mặc định.
        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(assignee.getId(), deadline)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value(assignee.getId()));
    }
}
