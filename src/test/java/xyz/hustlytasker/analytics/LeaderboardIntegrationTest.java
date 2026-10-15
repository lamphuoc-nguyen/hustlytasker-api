package xyz.hustlytasker.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P4 Giai đoạn C — {@code GET .../leaderboard} ({@code C1}-{@code C4}) và
 * {@code POST .../leaderboard/refresh} ({@code C5}/{@code C6}).
 *
 * <h2>Vì sao tích hợp thật, không Mockito</h2>
 * Ba mệnh đề đứng ở biên giới HTTP/Redis: guard {@code MEMBER} qua {@code WorkspaceAccessService}
 * thật, cache Redis thật (khoá mang {@code workspaceId}, {@code C4}/{@code C7}), và cooldown 30 giây
 * qua {@code RateLimitService} thật. Cùng lý lẽ {@code PresenceIntegrationTest} (P4 Giai đoạn B).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class LeaderboardIntegrationTest {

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

    @Autowired private org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;
    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private StringRedisTemplate stringRedisTemplate;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Workspace newWorkspace(String prefix) {
        Profile profile = profileRepository.save(Profile.builder().name(prefix + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(prefix + "_ws_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
    }

    private User newMember(Workspace ws, String prefix, UserRole role, WorkspaceRole wsRole) {
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID()).email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(role).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(wsRole).build());
        if (wsRole == WorkspaceRole.ADMIN) {
            xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), user.getId(), "VIEW_ANALYTICS");
            xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), user.getId(), "VIEW_MONEY");
        }
        return user;
    }

    private void newTask(Workspace ws, String assigneeId, String status, BigDecimal value) {
        taskRepository.save(Task.builder()
                .title("leaderboard-task-" + UUID.randomUUID())
                .workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).value(value)
                .isArchived(false).version(0).build());
    }

    /** A {@code CANCELLED} task: outside both {@code LEADERBOARD_REVENUE_STATUSES} and {@code PENDING_PAY}. */
    private void newCancelledTask(Workspace ws, String userId) {
        newTask(ws, userId, TaskStatusCatalog.CANCELLED, new BigDecimal("90"));
    }

    // ────────────────────────────────────────────────── C2/C2b · sắp xếp + ba con số doanh thu

    @Test
    void leaderboard_ordersByRevenueDescThenTaskCountDescThenNameAsc_withThreeRevenueFields() throws Exception {
        Workspace ws = newWorkspace("c2");
        User caller = newMember(ws, "c2_caller", UserRole.USER, WorkspaceRole.ADMIN);
        User top = newMember(ws, "c2_top", UserRole.USER, WorkspaceRole.MEMBER);
        User second = newMember(ws, "c2_second", UserRole.USER, WorkspaceRole.MEMBER);

        // top: COMPLETED(200) → revenue=200, taskCount=1. Spec v2 R10/Q4 (W1-B): Revision is pending pay only (no longer
        // revenue too, so tentativeRevenue counts it once), and Quá hạn is not pending at all:
        // pendingRevenue = REVISION(100) + IN_PROGRESS(50) = 150; OVERDUE(40) counts nowhere.
        newTask(ws, top.getId(), TaskStatusCatalog.COMPLETED, new BigDecimal("200"));
        newTask(ws, top.getId(), TaskStatusCatalog.REVISION, new BigDecimal("100"));
        newTask(ws, top.getId(), TaskStatusCatalog.IN_PROGRESS, new BigDecimal("50"));
        newTask(ws, top.getId(), TaskStatusCatalog.OVERDUE, new BigDecimal("40"));
        // second: doanh thu thấp hơn hẳn.
        newTask(ws, second.getId(), TaskStatusCatalog.COMPLETED, new BigDecimal("100"));

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/leaderboard")
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].userId").value(top.getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(200))
                .andExpect(jsonPath("$.data[0].pendingRevenue").value(150))
                .andExpect(jsonPath("$.data[0].tentativeRevenue").value(350))
                .andExpect(jsonPath("$.data[0].taskCount").value(1))
                .andExpect(jsonPath("$.data[1].userId").value(second.getId()))
                .andExpect(jsonPath("$.data[1].revenue").value(100));
    }

    /**
     * Spec v2 R10 (W1-B, replaces C2b "COMPLETED + REVISION"): a Revision task is pending pay, not revenue — the editor
     * shows on the board with revenue 0 and the task in pendingRevenue.
     */
    @Test
    void leaderboard_countsRevisionAsPendingNotRevenue_R10() throws Exception {
        Workspace ws = newWorkspace("revision");
        User caller = newMember(ws, "revision_caller", UserRole.USER, WorkspaceRole.ADMIN);
        User editor = newMember(ws, "revision_editor", UserRole.USER, WorkspaceRole.MEMBER);
        newTask(ws, editor.getId(), TaskStatusCatalog.REVISION, new BigDecimal("77"));

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/leaderboard")
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(editor.getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(0))
                .andExpect(jsonPath("$.data[0].pendingRevenue").value(77))
                .andExpect(jsonPath("$.data[0].taskCount").value(0));
    }

    /**
     * Round A2 (owner Q3, 2026-10-12; replaces C2b "an error-only person is on the board"): error logs are gone from the system
     * (round E's V86 dropped their tables). The board lists the people with revenue or pending pay only: a person whose only
     * task is cancelled is NOT listed, and an editor's cancelled tasks change nothing in the figures.
     */
    @Test
    void leaderboard_ignoresCancelledOnlyPeople_andCancelledTasks() throws Exception {
        Workspace ws = newWorkspace("errlog");
        User caller = newMember(ws, "errlog_caller", UserRole.USER, WorkspaceRole.ADMIN);
        User errorOnly = newMember(ws, "errlog_only", UserRole.USER, WorkspaceRole.MEMBER);
        User editor = newMember(ws, "errlog_editor", UserRole.USER, WorkspaceRole.MEMBER);
        newCancelledTask(ws, errorOnly.getId());
        newTask(ws, editor.getId(), TaskStatusCatalog.COMPLETED, new BigDecimal("120"));
        newCancelledTask(ws, editor.getId());
        newCancelledTask(ws, editor.getId());

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/leaderboard")
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(editor.getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(120))
                .andExpect(jsonPath("$.data[0].taskCount").value(1));
    }

    /** Hệ cũ: {@code user.findMany({ role: 'USER' } })} — ADMIN/CLIENT có task vẫn không lên bảng. */
    @Test
    void leaderboard_excludesNonUserRoleAssignees() throws Exception {
        Workspace ws = newWorkspace("role");
        User caller = newMember(ws, "role_caller", UserRole.USER, WorkspaceRole.ADMIN);
        User adminAssignee = newMember(ws, "role_admin", UserRole.ADMIN, WorkspaceRole.ADMIN);
        newTask(ws, adminAssignee.getId(), TaskStatusCatalog.COMPLETED, new BigDecimal("500"));

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/leaderboard")
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ────────────────────────────────────────────────── C1 · top 10

    @Test
    void leaderboard_limitsToTop10() throws Exception {
        Workspace ws = newWorkspace("top10");
        User caller = newMember(ws, "top10_caller", UserRole.USER, WorkspaceRole.ADMIN);
        for (int i = 0; i < 11; i++) {
            User u = newMember(ws, "top10_u" + i, UserRole.USER, WorkspaceRole.MEMBER);
            newTask(ws, u.getId(), TaskStatusCatalog.COMPLETED, new BigDecimal(100 - i));
        }

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/leaderboard")
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(10));
    }

    // ────────────────────────────────────────────────── guard MEMBER + IDOR

    @Test
    void leaderboard_and_refresh_denyNonMember_sameGenericResponseAsRandomUuid() throws Exception {
        Workspace ws = newWorkspace("idor");
        newMember(ws, "idor_owner", UserRole.USER, WorkspaceRole.ADMIN);
        User intruder = userRepository.save(User.builder()
                .username("idor_intruder_" + UUID.randomUUID()).email("idor_intruder_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        String token = bearerFor(intruder);
        String randomWorkspaceId = UUID.randomUUID().toString();

        verifyIdorProtection(
                get("/api/v1/workspaces/" + ws.getId() + "/leaderboard").header("Authorization", token),
                get("/api/v1/workspaces/" + randomWorkspaceId + "/leaderboard").header("Authorization", token));

        verifyIdorProtection(
                post("/api/v1/workspaces/" + ws.getId() + "/leaderboard/refresh").with(csrf()).header("Authorization", token),
                post("/api/v1/workspaces/" + randomWorkspaceId + "/leaderboard/refresh").with(csrf()).header("Authorization", token));
    }

    private void verifyIdorProtection(MockHttpServletRequestBuilder forForeign, MockHttpServletRequestBuilder forRandom) throws Exception {
        var foreign = mockMvc.perform(forForeign).andExpect(status().isForbidden()).andReturn();
        var random = mockMvc.perform(forRandom).andExpect(status().isForbidden()).andReturn();
        String foreignBody = foreign.getResponse().getContentAsString();
        String randomBody = random.getResponse().getContentAsString();
        assertTrue(foreignBody.contains("\"code\":1103"), foreignBody);
        assertEquals(foreignBody, randomBody);
    }

    // ────────────────────────────────────────────────── C4/C7 · cache theo workspace

    /**
     * {@code C4}/{@code C7} — {@code P4-8}: hệ cũ để tag cache TOÀN CỤC, một thành viên tenant A vô
     * hiệu hoá được cache của tenant B. Bản port khoá {@code leaderboard:v2:{workspaceId}} cho CẢ đọc lẫn
     * xoá — refresh workspace A KHÔNG được đụng tới cache của workspace B.
     */
    @Test
    void refresh_onlyEvictsOwnWorkspaceCache_neverAnotherTenants() throws Exception {
        Workspace wsA = newWorkspace("cache_a");
        User callerA = newMember(wsA, "cache_a_caller", UserRole.USER, WorkspaceRole.ADMIN);
        Workspace wsB = newWorkspace("cache_b");
        User callerB = newMember(wsB, "cache_b_caller", UserRole.USER, WorkspaceRole.ADMIN);

        // Đọc một lượt để cả hai workspace đều có cache.
        mockMvc.perform(get("/api/v1/workspaces/" + wsA.getId() + "/leaderboard").header("Authorization", bearerFor(callerA)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/workspaces/" + wsB.getId() + "/leaderboard").header("Authorization", bearerFor(callerB)))
                .andExpect(status().isOk());

        assertNotNull(stringRedisTemplate.opsForValue().get("leaderboard:v2:" + wsA.getId()));
        assertNotNull(stringRedisTemplate.opsForValue().get("leaderboard:v2:" + wsB.getId()));

        mockMvc.perform(post("/api/v1/workspaces/" + wsA.getId() + "/leaderboard/refresh")
                        .with(csrf()).header("Authorization", bearerFor(callerA)))
                .andExpect(status().isOk());

        assertNull(stringRedisTemplate.opsForValue().get("leaderboard:v2:" + wsA.getId()));
        assertNotNull(stringRedisTemplate.opsForValue().get("leaderboard:v2:" + wsB.getId()));
    }

    // ────────────────────────────────────────────────── C6 · cooldown 30s, mã lỗi riêng

    @Test
    void refresh_secondCallWithin30Seconds_returnsDedicatedCooldownCode_notGenericTooManyRequests() throws Exception {
        Workspace ws = newWorkspace("cooldown");
        User caller = newMember(ws, "cooldown_caller", UserRole.USER, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/leaderboard/refresh")
                        .with(csrf()).header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/leaderboard/refresh")
                        .with(csrf()).header("Authorization", bearerFor(caller)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(1245));
    }
}
