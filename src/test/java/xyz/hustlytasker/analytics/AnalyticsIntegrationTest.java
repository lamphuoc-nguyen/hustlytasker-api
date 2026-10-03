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
import xyz.hustlytasker.payroll.entity.ErrorLog;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P4 Giai đoạn D — {@code GET .../analytics} ({@code D3}/{@code D5}),
 * {@code GET .../analytics/users/{id}/error-details} ({@code D2b}) và
 * {@code DELETE .../analytics/error-logs/{id}} ({@code D6}).
 *
 * <h2>Vì sao tích hợp thật, không Mockito</h2>
 * Ba mệnh đề nặng nhất của giai đoạn này đứng ở biên giới HTTP/DB chứ không ở method: guard
 * {@code ADMIN} và guard hai nhánh "admin HOẶC chính chủ" qua {@code WorkspaceAccessService} thật
 * ({@code D7}), lá chắn tenant của lệnh xoá nằm trong mệnh đề {@code WHERE} của một câu JPQL
 * ({@code P4-22} — một mock repository sẽ "xanh" kể cả khi mệnh đề đó bị gỡ), và lời gọi audit để
 * TRẦN chỉ có nghĩa khi có transaction thật (luật P7 F1 vế (b)). Cùng lý lẽ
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
    @Autowired private ErrorLogRepository errorLogRepository;
    @Autowired private AuditLogRepository auditLogRepository;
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

    private void newTask(Workspace ws, String assigneeId, String status) {
        taskRepository.save(Task.builder()
                .title("analytics-task-" + UUID.randomUUID())
                .workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).value(BigDecimal.ZERO)
                .isArchived(false).isPenalized(false).version(0).build());
    }

    /**
     * Một mục từ điển lỗi. ⚠️ Bảng {@code ErrorDictionary} là TOÀN CỤC ({@code P4-20}) — không cột
     * {@code workspaceId} lẫn {@code profileId} — nên mục tạo ở đây hiện trong MỌI workspace của mọi
     * test trong lớp này. Vì thế mọi assert về {@code error-details} phải đếm/lọc theo {@code code}
     * của chính nó chứ không dựa vào tổng số dòng trả về.
     */
    private String newErrorDictionaryEntry(String code, boolean active) {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update(
                "INSERT INTO \"ErrorDictionary\" (id, code, description, \"isActive\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)",
                id, code, "mô tả " + code, active);
        return id;
    }

    /** Task mang {@code CANCELLED} — NGOÀI {@code ANALYTICS_COMPLETED_STATUSES} nên không lẫn vào {@code completedTasks}. */
    private String newErrorLog(Workspace ws, String userId, String errorDictionaryId, int frequency, int score) {
        Task task = taskRepository.save(Task.builder()
                .title("errorlog-task-" + UUID.randomUUID())
                .workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(userId).status(TaskStatusCatalog.CANCELLED).value(BigDecimal.ZERO)
                .isArchived(false).isPenalized(false).version(0).build());

        String id = UUID.randomUUID().toString();
        errorLogRepository.save(ErrorLog.builder()
                .id(id).taskId(task.getId()).userId(userId).errorId(errorDictionaryId)
                .frequency(frequency).calculatedScore(score).detectedById(userId)
                .createdAt(LocalDateTime.now()).workspaceId(ws.getId()).build());
        return id;
    }

    // ────────────────────────────────────────────── D3/D5 · bảng tổng hợp

    /**
     * {@code D3} — hợp của HAI tập userId, {@code completedTasks} đếm CHỈ {@code COMPLETED} (spec v2 R10 — trước W1-B nó
     * đếm cả {@code REVISION}, D5), {@code totalPenalty} là tổng {@code calculatedScore}, sắp xếp điểm phạt giảm dần.
     */
    @Test
    void analytics_unionsTaskAndErrorLogUsers_countsOnlyCompleted_R10_ordersByPenaltyDesc() throws Exception {
        Workspace ws = newWorkspace("d3");
        User admin = newMember(ws, "d3_admin", WorkspaceRole.ADMIN);
        User worker = newMember(ws, "d3_worker", WorkspaceRole.MEMBER);
        User errorOnly = newMember(ws, "d3_erroronly", WorkspaceRole.MEMBER);
        String dictId = newErrorDictionaryEntry("D3_" + UUID.randomUUID(), true);

        // worker: 1 task tính là hoàn tất (COMPLETED); REVISION (R10) và IN_PROGRESS không tính.
        newTask(ws, worker.getId(), TaskStatusCatalog.COMPLETED);
        newTask(ws, worker.getId(), TaskStatusCatalog.REVISION);
        newTask(ws, worker.getId(), TaskStatusCatalog.IN_PROGRESS);
        newErrorLog(ws, worker.getId(), dictId, 1, 3);

        // errorOnly: không task nào hoàn tất, chỉ có lỗi — vẫn phải lên bảng, với completedTasks = 0.
        newErrorLog(ws, errorOnly.getId(), dictId, 2, 9);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(errorOnly.getId()))
                .andExpect(jsonPath("$.data[0].totalPenalty").value(9))
                .andExpect(jsonPath("$.data[0].completedTasks").value(0))
                .andExpect(jsonPath("$.data[1].id").value(worker.getId()))
                .andExpect(jsonPath("$.data[1].totalPenalty").value(3))
                .andExpect(jsonPath("$.data[1].completedTasks").value(1));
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
    void analytics_deniesPlainMember_withRealErrorNotEmptyArray() throws Exception {
        Workspace ws = newWorkspace("d4");
        User member = newMember(ws, "d4_member", WorkspaceRole.MEMBER);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    // ────────────────────────────────────────────── D2b · hồ sơ vi phạm

    /**
     * {@code D2b} — duyệt TỪ ĐIỂN chứ không duyệt sổ lỗi: mã chưa vi phạm vẫn có mặt với 0/0, và mã
     * đã tắt ({@code isActive = false}) thì không. Thứ tự: có vi phạm lên trước.
     */
    @Test
    void errorDetails_returnsWholeActiveDictionary_zeroRowsIncluded_inactiveExcluded() throws Exception {
        Workspace ws = newWorkspace("d2b");
        User admin = newMember(ws, "d2b_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "d2b_staff", WorkspaceRole.MEMBER);

        String marker = UUID.randomUUID().toString().substring(0, 8);
        String violated = newErrorDictionaryEntry("AAA_" + marker, true);
        String untouched = newErrorDictionaryEntry("BBB_" + marker, true);
        String disabled = newErrorDictionaryEntry("CCC_" + marker, false);
        newErrorLog(ws, staff.getId(), violated, 3, 12);
        newErrorLog(ws, staff.getId(), disabled, 5, 20);

        String body = mockMvc.perform(
                        get("/api/v1/workspaces/" + ws.getId() + "/analytics/users/" + staff.getId() + "/error-details")
                                .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                // Mã đã vi phạm đứng TRƯỚC mọi mã 0 lần, nên nó là phần tử đầu tiên của cả danh sách.
                .andExpect(jsonPath("$.data[0].errorId").value(violated))
                .andExpect(jsonPath("$.data[0].totalFrequency").value(3))
                .andExpect(jsonPath("$.data[0].totalPenalty").value(12))
                .andReturn().getResponse().getContentAsString();

        // Mã chưa vi phạm CÓ mặt (0/0); mã đã tắt KHÔNG, dù người này có lỗi thuộc mã đó.
        assertTrue(body.contains(untouched), "mã chưa vi phạm phải có mặt với 0/0: " + body);
        assertTrue(!body.contains(disabled), "mã đã tắt không được xuất hiện: " + body);
    }

    /**
     * {@code P4-22} — bộ lọc {@code workspaceId} của câu {@code groupBy}. Hệ cũ viết
     * {@code where: { userId }} và trông như không lọc tenant (extension chèn ngầm); nếu bản port bỏ
     * mệnh đề đó thì lỗi của người này ở workspace khác sẽ cộng dồn vào đây.
     */
    @Test
    void errorDetails_neverSumsErrorLogsFromAnotherWorkspace() throws Exception {
        Workspace wsA = newWorkspace("scope_a");
        Workspace wsB = newWorkspace("scope_b");
        User admin = newMember(wsA, "scope_admin", WorkspaceRole.ADMIN);
        User staff = newMember(wsA, "scope_staff", WorkspaceRole.MEMBER);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(staff.getId()).workspaceId(wsB.getId()).role(WorkspaceRole.MEMBER).build());

        String dictId = newErrorDictionaryEntry("SCOPE_" + UUID.randomUUID(), true);
        newErrorLog(wsA, staff.getId(), dictId, 1, 4);
        newErrorLog(wsB, staff.getId(), dictId, 7, 70);

        mockMvc.perform(get("/api/v1/workspaces/" + wsA.getId() + "/analytics/users/" + staff.getId() + "/error-details")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].errorId").value(dictId))
                .andExpect(jsonPath("$.data[0].totalFrequency").value(1))
                .andExpect(jsonPath("$.data[0].totalPenalty").value(4));
    }

    /**
     * Guard HAI NHÁNH (msg#31), và mỗi nhánh được ghim RIÊNG: một {@code MEMBER} thường xem được hồ
     * sơ của CHÍNH MÌNH, nhưng không xem được của người khác.
     *
     * <p>⚠️ Nhánh "admin xem người khác" là thứ bản đang chạy của hệ cũ KHÔNG làm được
     * ({@code P4-18}: {@code isGlobalAdmin} hard-code {@code false} ⇒ panel trắng). Bản port khôi
     * phục theo diagram + ghi chú sửa lỗi của chính hệ cũ, nên nhánh này cũng có test riêng ở
     * {@code errorDetails_returnsWholeActiveDictionary_*} phía trên (caller ở đó là admin, target là
     * người khác).
     */
    @Test
    void errorDetails_memberSeesOwnProfile_butNotAnotherPersons() throws Exception {
        Workspace ws = newWorkspace("selfonly");
        User self = newMember(ws, "selfonly_self", WorkspaceRole.MEMBER);
        User other = newMember(ws, "selfonly_other", WorkspaceRole.MEMBER);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics/users/" + self.getId() + "/error-details")
                        .header("Authorization", bearerFor(self)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics/users/" + other.getId() + "/error-details")
                        .header("Authorization", bearerFor(self)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    /**
     * Nhánh "chính chủ" KHÔNG được phép bỏ qua nhánh "là thành viên" — người ngoài workspace truyền
     * {@code targetUserId} là chính mình vẫn phải bị chặn. Đây là lý do guard viết hai bước
     * (verify MEMBER trước, rồi mới xét self/admin) chứ không gộp thành {@code isAdmin || isSelf}.
     */
    @Test
    void errorDetails_outsiderAskingForOwnProfileIsStillDenied() throws Exception {
        Workspace ws = newWorkspace("outsider");
        newMember(ws, "outsider_admin", WorkspaceRole.ADMIN);
        User outsider = userRepository.save(User.builder()
                .username("outsider_" + UUID.randomUUID()).email("outsider_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/analytics/users/" + outsider.getId() + "/error-details")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // ────────────────────────────────────────────── D6 · gỡ một dòng sổ lỗi

    /** {@code D6} — xoá thật, và ghi đúng một dòng {@code analytics.error_log_removed} vào {@code AuditLog}. */
    @Test
    void removeErrorLog_deletesRow_andWritesAuditTrail() throws Exception {
        Workspace ws = newWorkspace("d6");
        User admin = newMember(ws, "d6_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "d6_staff", WorkspaceRole.MEMBER);
        String dictId = newErrorDictionaryEntry("D6_" + UUID.randomUUID(), true);
        String errorLogId = newErrorLog(ws, staff.getId(), dictId, 1, 5);

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/analytics/error-logs/" + errorLogId)
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());

        assertTrue(errorLogRepository.findById(errorLogId).isEmpty(), "hàng ErrorLog phải bị xoá cứng");

        List<AuditLog> trail = auditLogRepository
                .findByWorkspaceIdAndTargetTypeAndTargetIdOrderByCreatedAtAsc(ws.getId(), "ErrorLog", errorLogId);
        assertEquals(1, trail.size(), "phải có đúng một dòng audit");
        assertEquals("analytics.error_log_removed", trail.get(0).getAction());
        assertEquals(admin.getId(), trail.get(0).getActorUserId());
    }

    /**
     * {@code P4-22} — lá chắn IDOR của lệnh xoá. Admin hợp lệ của workspace A cầm id của workspace B
     * phải nhận {@code ERROR_LOG_NOT_FOUND} (1246) và hàng của B phải CÒN NGUYÊN. Hệ cũ viết
     * {@code delete({ where: { id } })}, nên một bản port chép y hệt thành {@code deleteById} sẽ làm
     * test này đỏ — đó chính là điều nó tồn tại để bắt.
     */
    @Test
    void removeErrorLog_cannotDeleteAnotherWorkspacesRow_andRowSurvives() throws Exception {
        Workspace wsA = newWorkspace("idor_a");
        Workspace wsB = newWorkspace("idor_b");
        User adminA = newMember(wsA, "idor_admin_a", WorkspaceRole.ADMIN);
        User staffB = newMember(wsB, "idor_staff_b", WorkspaceRole.MEMBER);
        String dictId = newErrorDictionaryEntry("IDOR_" + UUID.randomUUID(), true);
        String foreignErrorLogId = newErrorLog(wsB, staffB.getId(), dictId, 1, 5);

        mockMvc.perform(delete("/api/v1/workspaces/" + wsA.getId() + "/analytics/error-logs/" + foreignErrorLogId)
                        .with(csrf()).header("Authorization", bearerFor(adminA)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1246));

        assertTrue(errorLogRepository.findById(foreignErrorLogId).isPresent(),
                "hàng của workspace khác phải còn nguyên");
    }

    /** Id không tồn tại và id của tenant khác trả về CÙNG một response — không xác nhận sự tồn tại. */
    @Test
    void removeErrorLog_unknownIdAndForeignIdAreIndistinguishable() throws Exception {
        Workspace wsA = newWorkspace("indist_a");
        Workspace wsB = newWorkspace("indist_b");
        User adminA = newMember(wsA, "indist_admin", WorkspaceRole.ADMIN);
        User staffB = newMember(wsB, "indist_staff", WorkspaceRole.MEMBER);
        String dictId = newErrorDictionaryEntry("INDIST_" + UUID.randomUUID(), true);
        String foreignErrorLogId = newErrorLog(wsB, staffB.getId(), dictId, 1, 5);

        String forForeign = performDelete(delete("/api/v1/workspaces/" + wsA.getId()
                + "/analytics/error-logs/" + foreignErrorLogId).with(csrf()).header("Authorization", bearerFor(adminA)));
        String forRandom = performDelete(delete("/api/v1/workspaces/" + wsA.getId()
                + "/analytics/error-logs/" + UUID.randomUUID()).with(csrf()).header("Authorization", bearerFor(adminA)));

        assertEquals(forForeign, forRandom);
    }

    private String performDelete(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
    }

    /**
     * {@code P4-19} — hệ cũ kiểm hai lớp và lớp thứ hai ({@code workspaceRole !== 'ADMIN'}) loại nhầm
     * OWNER, dù OWNER đã qua được cổng {@code verifyWorkspaceAccess(ADMIN)}. Bản port dùng một cổng
     * {@code isAtLeast(ADMIN)}: OWNER gỡ được, {@code MEMBER} thì không.
     */
    @Test
    void removeErrorLog_ownerIsAllowed_memberIsNot() throws Exception {
        Workspace ws = newWorkspace("owner");
        User owner = newMember(ws, "owner_owner", WorkspaceRole.OWNER);
        User member = newMember(ws, "owner_member", WorkspaceRole.MEMBER);
        String dictId = newErrorDictionaryEntry("OWNER_" + UUID.randomUUID(), true);
        String blockedId = newErrorLog(ws, member.getId(), dictId, 1, 5);
        String ownerDeletableId = newErrorLog(ws, member.getId(), dictId, 1, 5);

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/analytics/error-logs/" + blockedId)
                        .with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        assertTrue(errorLogRepository.findById(blockedId).isPresent(), "MEMBER không được gỡ");

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/analytics/error-logs/" + ownerDeletableId)
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
        assertTrue(errorLogRepository.findById(ownerDeletableId).isEmpty(), "OWNER phải gỡ được");
    }

    // ────────────────────────────────────────────── D7 · IDOR cho cả ba endpoint

    /**
     * {@code D7} — người ngoài workspace nhận CÙNG một response cho workspace có thật và cho một
     * UUID bịa ra, ở CẢ BA endpoint. Khuôn {@code verifyIdorProtection} của
     * {@code LeaderboardIntegrationTest}.
     */
    @Test
    void allThreeEndpoints_denyNonMember_sameGenericResponseAsRandomUuid() throws Exception {
        Workspace ws = newWorkspace("d7");
        User insider = newMember(ws, "d7_insider", WorkspaceRole.ADMIN);
        User intruder = userRepository.save(User.builder()
                .username("d7_intruder_" + UUID.randomUUID()).email("d7_intruder_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        String token = bearerFor(intruder);
        String randomWorkspaceId = UUID.randomUUID().toString();
        String randomErrorLogId = UUID.randomUUID().toString();

        verifyIdorProtection(
                get("/api/v1/workspaces/" + ws.getId() + "/analytics").header("Authorization", token),
                get("/api/v1/workspaces/" + randomWorkspaceId + "/analytics").header("Authorization", token));

        verifyIdorProtection(
                get("/api/v1/workspaces/" + ws.getId() + "/analytics/users/" + insider.getId() + "/error-details")
                        .header("Authorization", token),
                get("/api/v1/workspaces/" + randomWorkspaceId + "/analytics/users/" + insider.getId() + "/error-details")
                        .header("Authorization", token));

        verifyIdorProtection(
                delete("/api/v1/workspaces/" + ws.getId() + "/analytics/error-logs/" + randomErrorLogId)
                        .with(csrf()).header("Authorization", token),
                delete("/api/v1/workspaces/" + randomWorkspaceId + "/analytics/error-logs/" + randomErrorLogId)
                        .with(csrf()).header("Authorization", token));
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
