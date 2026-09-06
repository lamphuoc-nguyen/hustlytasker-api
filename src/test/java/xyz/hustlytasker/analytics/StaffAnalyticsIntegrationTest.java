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
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.crm.entity.Project;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.payroll.entity.ErrorLog;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P4 Giai đoạn E — {@code GET .../analytics/users/{id}/performance} và
 * {@code GET .../analytics/users/{id}/error-logs}.
 *
 * <h2>Lớp riêng, không nối thêm vào {@code AnalyticsIntegrationTest}</h2>
 * Giai đoạn E là lượt đầu tiên mà {@code analytics} đọc sang {@code client} và {@code crm}, và bộ
 * fixture của nó vì thế khác hẳn D (phải dựng {@code Client} + {@code Project} thật để có tên hiển
 * thị). Gộp vào lớp cũ sẽ làm mọi test của D phải mang theo hai bảng chúng không quan tâm.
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

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ErrorLogRepository errorLogRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private String performanceUrl(String workspaceId, String targetUserId) {
        return "/api/v1/workspaces/" + workspaceId + "/analytics/users/" + targetUserId + "/performance";
    }

    private String errorLogsUrl(String workspaceId, String targetUserId) {
        return "/api/v1/workspaces/" + workspaceId + "/analytics/users/" + targetUserId + "/error-logs";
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
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(wsRole).build());
        return user;
    }

    private Task newTask(Workspace ws, String assigneeId, String status, Integer clientId, Integer projectId) {
        return taskRepository.save(Task.builder()
                .title("staff-task-" + UUID.randomUUID())
                .workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).value(BigDecimal.ZERO)
                .clientId(clientId).projectId(projectId)
                .isArchived(false).isPenalized(false).version(0).build());
    }

    /** ⚠️ {@code ErrorDictionary} là bảng TOÀN CỤC ({@code P4-20}) — mọi mục tạo ở đây hiện trong mọi workspace. */
    private String newErrorDictionaryEntry(String code, boolean active) {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update(
                "INSERT INTO \"ErrorDictionary\" (id, code, description, \"isActive\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)",
                id, code, "mô tả " + code, active);
        return id;
    }

    private String newErrorLog(Workspace ws, String userId, String taskId, String errorDictionaryId,
                               String detectedById, int frequency, int score, LocalDateTime createdAt) {
        String id = UUID.randomUUID().toString();
        errorLogRepository.save(ErrorLog.builder()
                .id(id).taskId(taskId).userId(userId).errorId(errorDictionaryId)
                .frequency(frequency).calculatedScore(score).detectedById(detectedById)
                .createdAt(createdAt).workspaceId(ws.getId()).build());
        return id;
    }

    private Client newClient(Workspace ws, String name) {
        return clientRepository.save(Client.builder()
                .name(name).profileId(ws.getProfileId()).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Project newProject(Workspace ws, Integer clientId, String name) {
        return projectRepository.save(Project.builder()
                .name(name).clientId(clientId).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .createdAt(LocalDateTime.now()).build());
    }

    // ────────────────────────────────────────────── E1/E3 · performance

    /**
     * {@code E1}/{@code E3} — {@code taskCount} đếm {@code COMPLETED} + {@code REVISION} (KHÔNG mượn
     * {@code SALARY_COMPLETED}, {@code P4-12}), {@code totalPenalty} là tổng thô. Không trường nào
     * khác: {@code Q-P4-1} = (a) nên KHÔNG {@code errorRate}, KHÔNG {@code rank}.
     */
    @Test
    void performance_countsCompletedAndRevision_sumsPenalty_andCarriesNoRankFields() throws Exception {
        Workspace ws = newWorkspace("perf");
        User admin = newMember(ws, "perf_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "perf_staff", WorkspaceRole.MEMBER);
        String dictId = newErrorDictionaryEntry("PERF_" + UUID.randomUUID(), true);

        newTask(ws, staff.getId(), TaskStatusCatalog.COMPLETED, null, null);
        newTask(ws, staff.getId(), TaskStatusCatalog.REVISION, null, null);
        newTask(ws, staff.getId(), TaskStatusCatalog.IN_PROGRESS, null, null);
        Task penalised = newTask(ws, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);
        newErrorLog(ws, staff.getId(), penalised.getId(), dictId, admin.getId(), 1, 7, LocalDateTime.now());
        newErrorLog(ws, staff.getId(), penalised.getId(), dictId, admin.getId(), 2, 5, LocalDateTime.now());

        mockMvc.perform(get(performanceUrl(ws.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(2))
                .andExpect(jsonPath("$.data.totalPenalty").value(12))
                .andExpect(jsonPath("$.data.errorRate").doesNotExist())
                .andExpect(jsonPath("$.data.rank").doesNotExist());
    }

    /** Người chưa có task lẫn lỗi nào ⇒ {@code 0}/{@code 0} THẬT — cùng hình dạng với lỗi hệ thống ở test dưới. */
    @Test
    void performance_returnsZeroesForCleanStaff() throws Exception {
        Workspace ws = newWorkspace("clean");
        User admin = newMember(ws, "clean_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "clean_staff", WorkspaceRole.MEMBER);

        mockMvc.perform(get(performanceUrl(ws.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(0))
                .andExpect(jsonPath("$.data.totalPenalty").value(0));
    }

    /**
     * {@code D4} áp cho E: hệ cũ nuốt lỗi thành {@code { taskCount: 0, totalPenalty: 0 }} — hai con số
     * SAI trông hợp lệ, không phân biệt được với một nhân sự sạch sẽ (test ngay trên). Bản port trả
     * {@code 1103} thật.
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

    /** Trục tenant: task và lỗi ở workspace khác của CÙNG một người không được cộng vào. */
    @Test
    void performance_neverCountsAnotherWorkspacesTasksOrErrorLogs() throws Exception {
        Workspace wsA = newWorkspace("perfscope_a");
        Workspace wsB = newWorkspace("perfscope_b");
        User admin = newMember(wsA, "perfscope_admin", WorkspaceRole.ADMIN);
        User staff = newMember(wsA, "perfscope_staff", WorkspaceRole.MEMBER);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(staff.getId()).workspaceId(wsB.getId()).role(WorkspaceRole.MEMBER).build());
        String dictId = newErrorDictionaryEntry("PERFSCOPE_" + UUID.randomUUID(), true);

        newTask(wsA, staff.getId(), TaskStatusCatalog.COMPLETED, null, null);
        Task inA = newTask(wsA, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);
        newErrorLog(wsA, staff.getId(), inA.getId(), dictId, admin.getId(), 1, 3, LocalDateTime.now());

        // Ở workspace B: 5 task hoàn tất và một lỗi 99 điểm — không được lọt vào con số của A.
        for (int i = 0; i < 5; i++) {
            newTask(wsB, staff.getId(), TaskStatusCatalog.COMPLETED, null, null);
        }
        Task inB = newTask(wsB, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);
        newErrorLog(wsB, staff.getId(), inB.getId(), dictId, admin.getId(), 1, 99, LocalDateTime.now());

        mockMvc.perform(get(performanceUrl(wsA.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(1))
                .andExpect(jsonPath("$.data.totalPenalty").value(3));
    }

    // ────────────────────────────────────────────── E1 · hồ sơ vi phạm nhóm theo task

    /**
     * {@code E1} — nhóm theo task, task có lỗi MỚI NHẤT đứng đầu, trong mỗi task lỗi cũng mới-nhất-
     * trước; {@code totalPenalty} cộng theo từng task; {@code latestErrorAt} là mốc của lỗi mới nhất
     * TRONG TASK ĐÓ, không phải của cả hồ sơ. Tên khách và tên dự án được resolve thật (cạnh
     * {@code analytics -> client::repository} và {@code -> crm::repository} của Giai đoạn E).
     */
    @Test
    void errorLogs_groupsByTask_newestFirstAtBothLevels_withClientAndProjectNames() throws Exception {
        Workspace ws = newWorkspace("grp");
        User admin = newMember(ws, "grp_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "grp_staff", WorkspaceRole.MEMBER);
        String dictId = newErrorDictionaryEntry("GRP_" + UUID.randomUUID(), true);

        Client client = newClient(ws, "Khách Ánh Dương");
        Project project = newProject(ws, client.getId(), "Dự án Mùa Hè");

        Task older = newTask(ws, staff.getId(), TaskStatusCatalog.CANCELLED, client.getId(), project.getId());
        Task newer = newTask(ws, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);

        LocalDateTime base = LocalDateTime.of(2026, 9, 1, 8, 0);
        newErrorLog(ws, staff.getId(), older.getId(), dictId, admin.getId(), 1, 4, base);
        newErrorLog(ws, staff.getId(), older.getId(), dictId, admin.getId(), 2, 6, base.plusHours(1));
        newErrorLog(ws, staff.getId(), newer.getId(), dictId, admin.getId(), 3, 9, base.plusDays(1));

        mockMvc.perform(get(errorLogsUrl(ws.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                // Nhóm đầu = task có lỗi mới nhất.
                .andExpect(jsonPath("$.data[0].taskId").value(newer.getId()))
                .andExpect(jsonPath("$.data[0].totalPenalty").value(9))
                .andExpect(jsonPath("$.data[0].clientName").doesNotExist())
                .andExpect(jsonPath("$.data[0].projectName").doesNotExist())
                // Nhóm hai = task cũ hơn, hai lỗi, lỗi mới nhất (6 điểm) đứng trước.
                .andExpect(jsonPath("$.data[1].taskId").value(older.getId()))
                .andExpect(jsonPath("$.data[1].taskTitle").value(older.getTitle()))
                .andExpect(jsonPath("$.data[1].clientName").value("Khách Ánh Dương"))
                .andExpect(jsonPath("$.data[1].projectName").value("Dự án Mùa Hè"))
                .andExpect(jsonPath("$.data[1].totalPenalty").value(10))
                .andExpect(jsonPath("$.data[1].latestErrorAt").value(org.hamcrest.Matchers.startsWith("2026-09-01T09:00")))
                .andExpect(jsonPath("$.data[1].errors.length()").value(2))
                .andExpect(jsonPath("$.data[1].errors[0].penalty").value(6))
                .andExpect(jsonPath("$.data[1].errors[1].penalty").value(4));
    }

    /**
     * Luật đặt tên THỨ BA của P4 ({@code P4-17}): {@code nickname → username → "Hệ thống"}. Khác luật
     * của bảng vàng/bảng phân tích ({@code displayName} đứng đầu) — người phát hiện ở đây có
     * {@code displayName} nhưng nó phải bị BỎ QUA.
     */
    @Test
    void errorLogs_detectedByUsesNicknameThenUsername_ignoringDisplayName() throws Exception {
        Workspace ws = newWorkspace("name");
        User admin = newMember(ws, "name_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "name_staff", WorkspaceRole.MEMBER);

        User withNickname = newMember(ws, "name_nick", WorkspaceRole.ADMIN);
        withNickname.setDisplayName("TÊN ĐẦY ĐỦ KHÔNG ĐƯỢC DÙNG");
        withNickname.setNickname("Biệt danh");
        userRepository.save(withNickname);

        User withoutNickname = newMember(ws, "name_plain", WorkspaceRole.ADMIN);
        withoutNickname.setDisplayName("CŨNG KHÔNG ĐƯỢC DÙNG");
        userRepository.save(withoutNickname);

        String dictId = newErrorDictionaryEntry("NAME_" + UUID.randomUUID(), true);
        Task task = newTask(ws, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);
        LocalDateTime base = LocalDateTime.of(2026, 9, 2, 10, 0);
        newErrorLog(ws, staff.getId(), task.getId(), dictId, withoutNickname.getId(), 1, 1, base);
        newErrorLog(ws, staff.getId(), task.getId(), dictId, withNickname.getId(), 1, 1, base.plusMinutes(1));

        mockMvc.perform(get(errorLogsUrl(ws.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].errors[0].detectedBy").value("Biệt danh"))
                .andExpect(jsonPath("$.data[0].errors[1].detectedBy").value(withoutNickname.getUsername()));
    }

    /**
     * {@code P4-21}, mặt thứ hai. Màn này đọc mục từ điển qua quan hệ của chính dòng lỗi và KHÔNG lọc
     * {@code isActive} — nên một lỗi thuộc mã đã tắt vẫn hiện đủ mã + mô tả ở đây, dù nó biến mất khỏi
     * {@code .../error-details} của Giai đoạn D. Hai màn hình, hai luật, cùng một dòng dữ liệu.
     */
    @Test
    void errorLogs_stillShowErrorsFromDeactivatedDictionaryEntries_unlikeErrorDetails() throws Exception {
        Workspace ws = newWorkspace("inactive");
        User admin = newMember(ws, "inactive_admin", WorkspaceRole.ADMIN);
        User staff = newMember(ws, "inactive_staff", WorkspaceRole.MEMBER);

        String code = "INACTIVE_" + UUID.randomUUID();
        String dictId = newErrorDictionaryEntry(code, false);
        Task task = newTask(ws, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);
        newErrorLog(ws, staff.getId(), task.getId(), dictId, admin.getId(), 1, 8, LocalDateTime.now());

        mockMvc.perform(get(errorLogsUrl(ws.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].errors[0].errorCode").value(code));

        // Cùng dòng lỗi đó, nhìn qua endpoint của Giai đoạn D: mã đã tắt KHÔNG có mặt.
        String detailsBody = mockMvc.perform(
                        get("/api/v1/workspaces/" + ws.getId() + "/analytics/users/" + staff.getId() + "/error-details")
                                .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(!detailsBody.contains(code),
                "P4-21: màn error-details lọc isActive, màn error-logs thì không — " + detailsBody);
    }

    /** Trục tenant: lỗi của cùng người ở workspace khác không lọt vào hồ sơ này. */
    @Test
    void errorLogs_neverIncludeAnotherWorkspacesRows() throws Exception {
        Workspace wsA = newWorkspace("logscope_a");
        Workspace wsB = newWorkspace("logscope_b");
        User admin = newMember(wsA, "logscope_admin", WorkspaceRole.ADMIN);
        User staff = newMember(wsA, "logscope_staff", WorkspaceRole.MEMBER);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(staff.getId()).workspaceId(wsB.getId()).role(WorkspaceRole.MEMBER).build());
        String dictId = newErrorDictionaryEntry("LOGSCOPE_" + UUID.randomUUID(), true);

        Task inA = newTask(wsA, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);
        newErrorLog(wsA, staff.getId(), inA.getId(), dictId, admin.getId(), 1, 2, LocalDateTime.now());
        Task inB = newTask(wsB, staff.getId(), TaskStatusCatalog.CANCELLED, null, null);
        newErrorLog(wsB, staff.getId(), inB.getId(), dictId, admin.getId(), 1, 50, LocalDateTime.now());

        mockMvc.perform(get(errorLogsUrl(wsA.getId(), staff.getId()))
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].taskId").value(inA.getId()))
                .andExpect(jsonPath("$.data[0].totalPenalty").value(2));
    }

    // ────────────────────────────────────────────── E2/E4 · guard hai nhánh

    /**
     * {@code E4} — nhân sự A không xem được hồ sơ của nhân sự B, ở CẢ HAI endpoint; nhưng hồ sơ của
     * CHÍNH MÌNH thì xem được dù chỉ là {@code MEMBER}. Đó là hai nhánh của guard {@code E2}, và test
     * này ghim cả hai cạnh nhau để lượt sau không đọc nhầm thành "cụm này chỉ dành cho ADMIN".
     */
    @Test
    void bothEndpoints_letStaffSeeOwnProfile_butNeverAnotherStaffs() throws Exception {
        Workspace ws = newWorkspace("e4");
        User staffA = newMember(ws, "e4_a", WorkspaceRole.MEMBER);
        User staffB = newMember(ws, "e4_b", WorkspaceRole.MEMBER);
        String tokenA = bearerFor(staffA);

        mockMvc.perform(get(performanceUrl(ws.getId(), staffA.getId())).header("Authorization", tokenA))
                .andExpect(status().isOk());
        mockMvc.perform(get(errorLogsUrl(ws.getId(), staffA.getId())).header("Authorization", tokenA))
                .andExpect(status().isOk());

        mockMvc.perform(get(performanceUrl(ws.getId(), staffB.getId())).header("Authorization", tokenA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        mockMvc.perform(get(errorLogsUrl(ws.getId(), staffB.getId())).header("Authorization", tokenA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    /**
     * Nhánh "chính chủ" KHÔNG được đứng trước nhánh "là thành viên": người ngoài workspace trỏ vào
     * chính mình vẫn phải bị chặn. Đây là lý do guard viết hai bước chứ không gộp thành
     * {@code isAdmin || isSelf}.
     */
    @Test
    void bothEndpoints_denyOutsiderAskingForOwnProfile() throws Exception {
        Workspace ws = newWorkspace("outsider");
        newMember(ws, "outsider_admin", WorkspaceRole.ADMIN);
        User outsider = userRepository.save(User.builder()
                .username("outsider_" + UUID.randomUUID()).email("outsider_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        String token = bearerFor(outsider);

        mockMvc.perform(get(performanceUrl(ws.getId(), outsider.getId())).header("Authorization", token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        mockMvc.perform(get(errorLogsUrl(ws.getId(), outsider.getId())).header("Authorization", token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    /** {@code D7} áp cho hai endpoint mới: workspace có thật và UUID bịa ra cho CÙNG một response. */
    @Test
    void bothEndpoints_denyNonMember_sameGenericResponseAsRandomUuid() throws Exception {
        Workspace ws = newWorkspace("idor");
        User insider = newMember(ws, "idor_insider", WorkspaceRole.ADMIN);
        User intruder = userRepository.save(User.builder()
                .username("idor_intruder_" + UUID.randomUUID()).email("idor_intruder_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        String token = bearerFor(intruder);
        String randomWorkspaceId = UUID.randomUUID().toString();

        verifyIdorProtection(
                get(performanceUrl(ws.getId(), insider.getId())).header("Authorization", token),
                get(performanceUrl(randomWorkspaceId, insider.getId())).header("Authorization", token));

        verifyIdorProtection(
                get(errorLogsUrl(ws.getId(), insider.getId())).header("Authorization", token),
                get(errorLogsUrl(randomWorkspaceId, insider.getId())).header("Authorization", token));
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
