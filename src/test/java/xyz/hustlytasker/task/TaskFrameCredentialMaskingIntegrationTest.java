package xyz.hustlytasker.task;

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

import java.math.BigDecimal;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * C1-mask (audit F05 2026-08-19, Ưu tiên 1): {@code TaskFieldMasker} trước bản vá này chỉ che
 * {@code jobPriceUSD}/{@code profitVND} — {@code framePassword}/{@code frameUsername} (login
 * Frame.io) đi thẳng ra ngoài cho BẤT KỲ MEMBER nào của workspace, không riêng gì assignee của
 * task. Endpoint minh hoạ đúng lỗ hổng này trong code ĐANG CHẠY là {@code GET /api/v1/tasks/{id}}
 * (F05's C1 — danh sách phiên chợ — chưa có dòng code nào, xem F05_MARKETPLACE_CHECKLIST.md).
 *
 * <p>OPEN_ITEMS H3 (đóng F13 Giai đoạn E, 2026-08-30): {@code wageVND} join cùng nhóm che — cùng
 * endpoint đang chạy này trước bản vá cho MỌI MEMBER thấy tiền công của MỌI editor khác.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskFrameCredentialMaskingIntegrationTest {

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

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username)
                .email(username + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    @Test
    void memberWhoIsNotAssignee_getsFrameCredentialsMasked() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("MaskProfile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("MaskWS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());

        User assignee = newUser("assignee_" + UUID.randomUUID());
        User bystander = newUser("bystander_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(assignee.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(bystander.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        Task task = taskRepository.save(Task.builder()
                .title("Task with Frame.io login")
                .workspaceId(workspace.getId())
                .profileId(profile.getId())
                .assigneeId(assignee.getId())
                .status(TaskStatusCatalog.ASSIGNED)
                .claimSource(ClaimSource.ADMIN)
                .framePassword("s3cr3t-pass")
                .frameUsername("frame_login")
                .wageVND(new BigDecimal("800000"))
                .isArchived(false)
                .version(0)
                .build());

        // Editor scope: Bystander (MEMBER của cùng workspace, KHÔNG phải assignee) không còn thấy task của người khác —
        // cùng 404 TASK_NOT_FOUND như task không tồn tại, nên credential không có đường nào lộ ra.
        mockMvc.perform(get("/api/v1/tasks/" + task.getId())
                        .header("Authorization", bearerFor(bystander)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));

        // Task còn trong pool marketplace (chưa ai nhận): member nào cũng thấy, nhưng credential + tiền công vẫn bị che.
        Task pooled = taskRepository.save(Task.builder()
                .title("Pool task with Frame.io login")
                .workspaceId(workspace.getId())
                .profileId(profile.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .framePassword("pool-pass")
                .frameUsername("pool_login")
                .wageVND(new BigDecimal("700000"))
                .isArchived(false)
                .version(0)
                .build());
        mockMvc.perform(get("/api/v1/tasks/" + pooled.getId())
                        .header("Authorization", bearerFor(bystander)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Pool task with Frame.io login"))
                .andExpect(jsonPath("$.data.framePassword").value(nullValue()))
                .andExpect(jsonPath("$.data.frameUsername").value(nullValue()))
                .andExpect(jsonPath("$.data.wageVND").value(nullValue()));

        // Assignee: chính chủ task, phải vẫn thấy credential VÀ tiền công của chính mình để làm việc.
        mockMvc.perform(get("/api/v1/tasks/" + task.getId())
                        .header("Authorization", bearerFor(assignee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.framePassword").value("s3cr3t-pass"))
                .andExpect(jsonPath("$.data.frameUsername").value("frame_login"))
                .andExpect(jsonPath("$.data.wageVND").value(800000));
    }

    @Test
    void adminSeesFrameCredentialsRegardlessOfOwnership() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("MaskAdminProfile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("MaskAdminWS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());

        User admin = newUser("admin_" + UUID.randomUUID());
        User assignee = newUser("assignee2_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(assignee.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        Task task = taskRepository.save(Task.builder()
                .title("Admin visibility check")
                .workspaceId(workspace.getId())
                .profileId(profile.getId())
                .assigneeId(assignee.getId())
                .status(TaskStatusCatalog.ASSIGNED)
                .claimSource(ClaimSource.ADMIN)
                .framePassword("admin-visible-pass")
                .frameUsername("admin-visible-user")
                .wageVND(new BigDecimal("900000"))
                .isArchived(false)
                .version(0)
                .build());

        mockMvc.perform(get("/api/v1/tasks/" + task.getId())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.framePassword").value("admin-visible-pass"))
                .andExpect(jsonPath("$.data.frameUsername").value("admin-visible-user"))
                .andExpect(jsonPath("$.data.wageVND").value(nullValue())); // New Supervisor: credentials stay accessible; money needs a separate grant.
    }

    @Test
    void memberWhoIsNotAssignee_stillSeesNonCredentialFields() throws Exception {
        // Mask phải đúng phạm vi: chỉ 2 field credential + 2 field B5, không được che nhầm sang
        // field khác — cùng bài học đã pin ở TaskFieldMaskerTest.maskingDoesNotTouchOtherFields.
        Profile profile = profileRepository.save(Profile.builder().name("MaskScopeProfile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("MaskScopeWS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());

        User assignee = newUser("assignee3_" + UUID.randomUUID());
        User bystander = newUser("bystander3_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(assignee.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(bystander.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        // Editor scope: a bystander only sees a task still in the marketplace pool (unassigned) — that's where the
        // non-owner masking applies now; an assigned task of someone else is a 404 (see the first test).
        Task task = taskRepository.save(Task.builder()
                .title("Scope check")
                .workspaceId(workspace.getId())
                .profileId(profile.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .framePassword("s3cr3t-pass")
                .frameUsername("frame_login")
                .submissionFolder("https://drive.example.com/folder")
                .isArchived(false)
                .version(0)
                .build());

        // This fixture is inserted after Flyway. V97 retains legacy columns for recovery;
        // reads now use the canonical item which the migration/create service would write.
        jdbc.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url) VALUES (?,?,?,'SUBMISSION_FOLDER','URL',?)",
                UUID.randomUUID().toString(),task.getId(),workspace.getId(),"https://drive.example.com/folder");

        mockMvc.perform(get("/api/v1/tasks/" + task.getId())
                        .header("Authorization", bearerFor(bystander)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Scope check"))
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.WAITING_FOR_ASSIGN))
                .andExpect(jsonPath("$.data.framePassword").value(nullValue()))
                .andExpect(jsonPath("$.data.submissionFolder").value("https://drive.example.com/folder"));
    }
}
