package xyz.hustlytasker.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P4 Giai đoạn E — {@code GET .../analytics/users/{id}/performance}.
 *
 * <p><b>Round A2 (owner Q3, 2026-10-12):</b> điểm phạt / sổ ghi lỗi đã gỡ khỏi hệ thống. {@code GET .../users/{id}/error-logs}
 * không còn (404 — pinned in {@code AnalyticsIntegrationTest.removedErrorRoutes_answer404}), và
 * {@code performance} chỉ còn {@code taskCount}. The tests of the grouped "Hồ sơ vi phạm" screen (grouping by task, client /
 * project names, "detected by", deactivated dictionary entries, tenant scope of the error rows) are removed with the screen;
 * the performance tests keep their guard and tenant cases. Round E (owner decision 2026-10-13): V86 drops the error tables.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class StaffAnalyticsIntegrationTest {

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

    private String performanceUrl(String workspaceId, String targetUserId) {
        return "/api/v1/workspaces/" + workspaceId + "/analytics/users/" + targetUserId + "/performance";
    }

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
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID()).email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withPermissions(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(wsRole).build()), "VIEW_ANALYTICS");
        return user;
    }

    private Task newTask(Workspace ws, String assigneeId, String status) {
        return taskRepository.save(Task.builder()
                .title("staff-task-" + UUID.randomUUID())
                .workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).value(BigDecimal.ZERO)
                .isArchived(false).version(0).build());
    }

    // ────────────────────────────────────────────── E1/E3 · performance

    /**
     * {@code E1}/{@code E3} — {@code taskCount} đếm CHỈ {@code COMPLETED} (spec v2 R10). Round A2: no {@code totalPenalty} any
     * more; never {@code errorRate} / {@code rank} ({@code Q-P4-1} = (a)).
     */
    @Test
    void performance_countsOnlyCompleted_R10_carriesNoPenaltyOrRank() throws Exception {
        Workspace ws = newWorkspace("perf");
        User admin = newMember(ws, "perf_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "perf_staff", WorkspaceRole.MEMBER);

        newTask(ws, staff.getId(), TaskStatusCatalog.COMPLETED);
        newTask(ws, staff.getId(), TaskStatusCatalog.REVISION);
        newTask(ws, staff.getId(), TaskStatusCatalog.IN_PROGRESS);
        newTask(ws, staff.getId(), TaskStatusCatalog.CANCELLED);

        mockMvc.perform(get(performanceUrl(ws.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(1))
                .andExpect(jsonPath("$.data.totalPenalty").doesNotExist())
                .andExpect(jsonPath("$.data.errorRate").doesNotExist())
                .andExpect(jsonPath("$.data.rank").doesNotExist());
    }

    /** Người chưa có task nào ⇒ {@code 0} THẬT — cùng hình dạng với lỗi hệ thống ở test dưới. */
    @Test
    void performance_returnsZeroForCleanStaff() throws Exception {
        Workspace ws = newWorkspace("clean");
        User admin = newMember(ws, "clean_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "clean_staff", WorkspaceRole.MEMBER);

        mockMvc.perform(get(performanceUrl(ws.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(0));
    }

    /**
     * {@code D4} áp cho E: hệ cũ nuốt lỗi thành số 0 — một con số SAI trông hợp lệ, không phân biệt được với một nhân sự sạch
     * sẽ (test ngay trên). Bản port trả {@code 1103} thật.
     */
    @Test
    void performance_deniedCallerGetsRealError_notZeroesThatLookLikeCleanStaff() throws Exception {
        Workspace ws = newWorkspace("perfdeny");
        User member = newMember(ws, "perfdeny_member", WorkspaceRole.MEMBER);
        User other = newMember(ws, "perfdeny_other", WorkspaceRole.MEMBER);

        mockMvc.perform(get(performanceUrl(ws.getId(), other.getId()))
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    /** Trục tenant: task ở workspace khác của CÙNG một người không được cộng vào. */
    @Test
    void performance_neverCountsAnotherWorkspacesTasks() throws Exception {
        Workspace wsA = newWorkspace("perfscope_a");
        Workspace wsB = newWorkspace("perfscope_b");
        User admin = newMember(wsA, "perfscope_admin", WorkspaceRole.ADMIN);
        User staff = newMember(wsA, "perfscope_staff", WorkspaceRole.MEMBER);
        xyz.hustlytasker.support.TestAccess.withPermissions(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(staff.getId()).workspaceId(wsB.getId()).role(WorkspaceRole.MEMBER).build()), "VIEW_ANALYTICS");

        newTask(wsA, staff.getId(), TaskStatusCatalog.COMPLETED);
        for (int i = 0; i < 5; i++) {
            newTask(wsB, staff.getId(), TaskStatusCatalog.COMPLETED);
        }

        mockMvc.perform(get(performanceUrl(wsA.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(1));
    }

    // ────────────────────────────────────────────── E2 · guard

    /**
     * Một {@code MEMBER} thường KHÔNG xem được hồ sơ người khác (cần ADMIN), nhưng hồ sơ CHÍNH MÌNH thì xem được dù chỉ là
     * {@code MEMBER}. Đó là hai nhánh của guard {@code E2}.
     */
    @Test
    void performance_letsStaffSeeOwnProfile_butNeverAnotherStaffs() throws Exception {
        Workspace ws = newWorkspace("e4");
        User staffA = newMember(ws, "e4_a", WorkspaceRole.MEMBER);
        User staffB = newMember(ws, "e4_b", WorkspaceRole.MEMBER);
        String tokenA = bearerFor(staffA);

        mockMvc.perform(get(performanceUrl(ws.getId(), staffA.getId())).header("Authorization", tokenA))
                .andExpect(status().isOk());
        mockMvc.perform(get(performanceUrl(ws.getId(), staffB.getId())).header("Authorization", tokenA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    /**
     * Nhánh "chính chủ" KHÔNG được đứng trước nhánh "là thành viên": người ngoài workspace trỏ vào chính mình vẫn phải bị chặn.
     */
    @Test
    void performance_deniesOutsiderAskingForOwnProfile() throws Exception {
        Workspace ws = newWorkspace("outsider");
        newMember(ws, "outsider_admin", WorkspaceRole.ADMIN);
        User outsider = userRepository.save(User.builder()
                .username("outsider_" + UUID.randomUUID()).email("outsider_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());

        mockMvc.perform(get(performanceUrl(ws.getId(), outsider.getId())).header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    /** {@code D7}: workspace có thật và UUID bịa ra cho CÙNG một response. */
    @Test
    void performance_deniesNonMember_sameGenericResponseAsRandomUuid() throws Exception {
        Workspace ws = newWorkspace("idor");
        User insider = newMember(ws, "idor_insider", WorkspaceRole.ADMIN);
        User intruder = userRepository.save(User.builder()
                .username("idor_intruder_" + UUID.randomUUID()).email("idor_intruder_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        String token = bearerFor(intruder);

        verifyIdorProtection(
                get(performanceUrl(ws.getId(), insider.getId())).header("Authorization", token),
                get(performanceUrl(UUID.randomUUID().toString(), insider.getId())).header("Authorization", token));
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
