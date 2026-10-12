package xyz.hustlytasker.payroll;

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
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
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

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F13 Giai đoạn D — first test in the repo covering {@code TASK_ASSIGNEE_RANK_BLOCKED} against a
 * {@code MonthlyRank} row F13 (the {@code payroll} module) itself produced, rather than a Mockito
 * stub of {@link xyz.hustlytasker.task.rank.MonthlyRankQuery}. Proves the D1 port/adapter
 * ({@code payroll.rank.MonthlyRankQueryAdapter} implementing {@code task.rank.MonthlyRankQuery}) is
 * wired end to end: a rank row written through the real {@code MonthlyRankRepository} (the same one
 * {@code PayrollBonusServiceImpl.calculate} writes to) is actually read back by BOTH guard call sites —
 * {@code TaskServiceImpl.assignTask} (F04 C1) and {@code TaskMarketplaceServiceImpl.claim} (F05 A8).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollRankDGuardIntegrationTest {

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
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** Payroll period round A: a rank row belongs to a period; latestRankFor reads the newest LOCKED/CLOSED one. */
    private PayrollPeriod lockedPeriod(Workspace ws) {
        return payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId()).profileId(ws.getProfileId())
                .name("July 2026").status(PayrollPeriodStatus.LOCKED).lockedAt(java.time.LocalDateTime.now()).build());
    }

    @Test
    void assignTask_editorWithRankD_isRejected() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F13RankDProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 F13RankD_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());
        User admin = userRepository.save(User.builder()
                .username("f13_rankd_admin_" + UUID.randomUUID()).email("f13rankdadmin@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        User editor = userRepository.save(User.builder()
                .username("f13_rankd_editor_" + UUID.randomUUID()).email("f13rankdeditor@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());

        // Written through the REAL payroll repository — same one PayrollBonusServiceImpl.calculate uses,
        // just skipping the calculate() call itself since D8 shadow mode never writes a real letter yet.
        monthlyRankRepository.save(MonthlyRank.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).payrollPeriodId(lockedPeriod(ws).getId())
                .rank("D").totalTasks(5).totalPenalty(10).errorRate(25.0).build());

        Task task = taskRepository.save(Task.builder()
                .title("F13 RankD assign target").workspaceId(ws.getId()).profileId(profile.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).isPenalized(false).version(0).build());

        String assignBody = "{\"assigneeId\":\"" + editor.getId() + "\",\"version\":0}";
        mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/assignee")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType("application/json").content(assignBody))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"code\":1132")));

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getAssigneeId(), "rejected assignment must not partially apply");
    }

    @Test
    void claim_editorWithRankD_isRejected() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F13RankDClaimProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 F13RankDClaim_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).cycleMonth(8).cycleYear(2026).build());
        User editor = userRepository.save(User.builder()
                .username("f13_rankd_claim_editor_" + UUID.randomUUID()).email("f13rankdclaim@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());

        monthlyRankRepository.save(MonthlyRank.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).payrollPeriodId(lockedPeriod(ws).getId())
                .rank("D").totalTasks(5).totalPenalty(10).errorRate(25.0).build());

        Task task = taskRepository.save(Task.builder()
                .title("F13 RankD claim target").workspaceId(ws.getId()).profileId(profile.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).isPenalized(false).version(0).build());

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"code\":1132")));

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getAssigneeId(), "rejected claim must not partially apply");
    }
}
