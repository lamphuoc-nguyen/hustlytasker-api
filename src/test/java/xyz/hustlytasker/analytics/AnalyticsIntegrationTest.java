package xyz.hustlytasker.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P4 Giai đoạn D — {@code GET .../analytics} ({@code D3}/{@code D5}).
 *
 * <p><b>Round A2 (owner Q3, 2026-10-12): penalty points / error logs are gone from the system.</b> The table lists the people
 * with Completed tasks (no {@code totalPenalty}); {@code GET .../users/{id}/error-details}, {@code GET .../users/{id}/error-logs}
 * and {@code DELETE .../error-logs/{id}} answer 404 and never touch a legacy row. The tests of those routes (dictionary
 * listing, tenant scope of the error sums, the delete's IDOR shield and audit trail, OWNER/MEMBER on the delete) are removed
 * with the routes. Round E (owner decision 2026-10-13): V86 drops the {@code ErrorLog} / {@code ErrorDictionary} tables.
 *
 * <h2>Vì sao tích hợp thật, không Mockito</h2>
 * Guard {@code ADMIN} qua {@code WorkspaceAccessService} thật ({@code D7}) và routing thật (404 của các đường đã gỡ). Cùng lý lẽ
 * {@code PresenceIntegrationTest}/{@code LeaderboardIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AnalyticsIntegrationTest {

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
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Workspace newWorkspace(String prefix) {
        Profile profile = profileRepository.save(Profile.builder().name(prefix + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(prefix + "_ws_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
    }

    private User newMember(Workspace ws, String prefix, WorkspaceRole wsRole) {
        return newMember(ws, prefix, UserRole.USER, wsRole);
    }

    private User newMember(Workspace ws, String prefix, UserRole role, WorkspaceRole wsRole) {
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID()).email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(role).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(wsRole).build());
        return user;
    }

    private Task newTask(Workspace ws, String assigneeId, String status) {
        return taskRepository.save(Task.builder()
                .title("analytics-task-" + UUID.randomUUID())
                .workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).value(BigDecimal.ZERO)
                .isArchived(false).version(0).build());
    }

    // ────────────────────────────────────────────── D3/D5 · bảng tổng hợp

    /**
     * {@code D3} (round A2) — the people with at least one Completed task, {@code completedTasks} counting ONLY {@code COMPLETED}
     * (spec v2 R10), sorted by that count desc then name. A member without a Completed task is not listed, and no row carries
     * {@code totalPenalty}.
     */
    @Test
    void analytics_listsCompletedTaskPeople_countsOnlyCompleted_R10() throws Exception {
        Workspace ws = newWorkspace("d3");
        User admin = newMember(ws, "d3_admin", WorkspaceRole.ADMIN);
        xyz.hustlytasker.support.TestAccess.grant(jdbcTemplate, ws.getId(), admin.getId(), "VIEW_WORKLOAD");
        User busy = newMember(ws, "d3_busy", WorkspaceRole.MEMBER);
        User light = newMember(ws, "d3_light", WorkspaceRole.MEMBER);
        newMember(ws, "d3_nocompleted", WorkspaceRole.MEMBER);

        // light: 1 Completed (and a cancelled one, which does not count).
        newTask(ws, light.getId(), TaskStatusCatalog.COMPLETED);
        newTask(ws, light.getId(), TaskStatusCatalog.CANCELLED);
        // busy: 2 Completed; REVISION (R10) and IN_PROGRESS do not count.
        newTask(ws, busy.getId(), TaskStatusCatalog.COMPLETED);
        newTask(ws, busy.getId(), TaskStatusCatalog.COMPLETED);
        newTask(ws, busy.getId(), TaskStatusCatalog.REVISION);
        newTask(ws, busy.getId(), TaskStatusCatalog.IN_PROGRESS);
        // d3_nocompleted: a member without a Completed task — not on the table.

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(busy.getId()))
                .andExpect(jsonPath("$.data[0].completedTasks").value(2))
                .andExpect(jsonPath("$.data[0].totalPenalty").doesNotExist())
                .andExpect(jsonPath("$.data[1].id").value(light.getId()))
                .andExpect(jsonPath("$.data[1].completedTasks").value(1))
                .andExpect(jsonPath("$.data[1].totalPenalty").doesNotExist());
    }

    /**
     * ⚠️ Bảng phân tích KHÔNG lọc {@code role = USER}, khác bảng vàng của Giai đoạn C — hệ cũ viết
     * {@code user.findMany({ where: { id: { in: userIds } } })} không kèm role. Ghim để không ai
     * "thống nhất cho gọn" hai màn hình rồi làm biến mất hàng admin đang hiện.
     */
    @Test
    void analytics_includesAdminRoleAssignees_unlikeLeaderboard() throws Exception {
        Workspace ws = newWorkspace("role");
        User admin = newMember(ws, "role_admin", UserRole.ADMIN, WorkspaceRole.ADMIN);
        newTask(ws, admin.getId(), TaskStatusCatalog.COMPLETED);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(admin.getId()));
    }

    /**
     * {@code D4} — người không đủ quyền nhận LỖI THẬT, không phải mảng rỗng. Hệ cũ nuốt cả
     * {@code SECURITY_VIOLATION} lẫn lỗi DB thành {@code []}, nên "bị từ chối" và "chưa có dữ liệu"
     * không phân biệt được. Đây là chỗ bản port cố ý lệch — và test này là thứ giữ nó lệch.
     */
    @Test
    void analytics_memberSeesOwnWork_thenOwnerOffReturnsRealError() throws Exception {
        Workspace ws = newWorkspace("d4");
        User member = newMember(ws, "d4_member", WorkspaceRole.MEMBER);
        User other = newMember(ws, "d4_other", WorkspaceRole.MEMBER);
        newTask(ws, member.getId(), TaskStatusCatalog.COMPLETED);
        newTask(ws, other.getId(), TaskStatusCatalog.COMPLETED);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(member.getId()));

        jdbcTemplate.update("""
                INSERT INTO "MemberAccessGrant" (id, "workspaceId", "userId", permission, mode, source)
                VALUES (gen_random_uuid()::text, ?, ?, 'VIEW_WORKLOAD', 'OFF', 'OWNER_DIRECT')
                """, ws.getId(), member.getId());

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1615))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    // ────────────────────────────────────────────── Round A2 · removed error routes

    /**
     * Round A2 (owner Q3): the three error-log routes are gone — an old web build gets a plain 404 {@code NOT_FOUND} (not the
     * retired error-log code, not a 500), and nothing is audited. Round E: the tables themselves are gone (V86).
     */
    @Test
    void removedErrorRoutes_answer404() throws Exception {
        Workspace ws = newWorkspace("gone");
        User owner = newMember(ws, "gone_owner", WorkspaceRole.OWNER);
        User staff = newMember(ws, "gone_staff", WorkspaceRole.MEMBER);
        String errorLogId = UUID.randomUUID().toString();
        String base = "/api/v1/workspaces/" + ws.getId() + "/analytics";

        for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[]{
                get(base + "/users/" + staff.getId() + "/error-details"),
                get(base + "/users/" + staff.getId() + "/error-logs"),
                delete(base + "/error-logs/" + errorLogId).with(csrf())}) {
            mockMvc.perform(request.header("Authorization", bearerFor(owner)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(404))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }

        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM \"AuditLog\" WHERE action = 'analytics.error_log_removed' AND \"targetId\" = ?",
                Integer.class, errorLogId));
    }

    // ────────────────────────────────────────────── D7 · IDOR

    /**
     * {@code D7} — người ngoài workspace nhận CÙNG một response cho workspace có thật và cho một UUID bịa ra. Khuôn
     * {@code verifyIdorProtection} của {@code LeaderboardIntegrationTest}.
     */
    @Test
    void analytics_deniesNonMember_sameGenericResponseAsRandomUuid() throws Exception {
        Workspace ws = newWorkspace("d7");
        newMember(ws, "d7_insider", WorkspaceRole.ADMIN);
        User intruder = userRepository.save(User.builder()
                .username("d7_intruder_" + UUID.randomUUID()).email("d7_intruder_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        String token = bearerFor(intruder);

        verifyIdorProtection(
                get("/api/v1/workspaces/" + ws.getId() + "/analytics").header("Authorization", token),
                get("/api/v1/workspaces/" + UUID.randomUUID() + "/analytics").header("Authorization", token));
    }

    private void verifyIdorProtection(MockHttpServletRequestBuilder forForeign,
                                       MockHttpServletRequestBuilder forRandom) throws Exception {
        var foreign = mockMvc.perform(forForeign).andExpect(status().isForbidden()).andReturn();
        var random = mockMvc.perform(forRandom).andExpect(status().isForbidden()).andReturn();
        String foreignBody = foreign.getResponse().getContentAsString();
        String randomBody = random.getResponse().getContentAsString();
        assertTrue(foreignBody.contains("\"code\":1103"), foreignBody);
        assertEquals(foreignBody, randomBody);
    }
}
