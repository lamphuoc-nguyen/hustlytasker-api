package xyz.hustlytasker.task;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import org.springframework.jdbc.core.JdbcTemplate;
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

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * F05 Giai đoạn C (danh sách) + D (claim) — MockMvc end-to-end trên Postgres/Redis thật (Testcontainers).
 * A2 (CAS 4 điều kiện), A3 (thông báo mọi ADMIN/OWNER khi assignedById=null), A7 (rate limit
 * 60/giờ/user), A8 (Rank D guard), C1-C3 (danh sách, mask jobPriceUSD, lọc workspaceId), D2
 * (framePassword hiện ra sau claim). Cửa sổ 10 phút của E1 nằm riêng ở
 * {@link TaskMarketplaceReturnWindowIntegrationTest} (cần Clock tiêm được); guard trạng thái của E1
 * (isArchived/status, thêm sau review 2026-08-21) nằm ở cuối file này vì chạy được với đồng hồ thật.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskMarketplaceIntegrationTest {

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
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private NotificationRepository notificationRepository;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUp() {
        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDown() {
        auditLogger.detachAppender(auditAppender);
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private Workspace newWorkspace(boolean marketplaceOpen) {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(marketplaceOpen).build());
    }

    private void addMember(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private Task newWaitingTask(Workspace ws, String title) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0)
                .jobPriceUSD(new java.math.BigDecimal("50")).build());
    }

    // ---- C1: GET /workspaces/{id}/marketplace/tasks ----

    @Test
    void listReturnsEmptyWhenMarketplaceClosed_notAnError() throws Exception {
        Workspace ws = newWorkspace(false);
        User editor = newUser("c1_closed_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        newWaitingTask(ws, "Task A");

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace/tasks")
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(0))
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void listExcludesAlreadyAssignedAndArchivedAndWrongStatusTasks() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("c1_filter_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);

        Task waiting = newWaitingTask(ws, "Waiting task");
        taskRepository.save(Task.builder().title("Already assigned").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(editor.getId()).isArchived(false).version(0).build());
        taskRepository.save(Task.builder().title("Archived").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(true).version(0).build());
        // R5: row lệch — assigneeId null nhưng status không phải "Đang đợi giao" (mồ côi qua ON DELETE SET NULL).
        taskRepository.save(Task.builder().title("Orphaned in-progress").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.IN_PROGRESS).isArchived(false).version(0).build());

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace/tasks")
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].id").value(waiting.getId()));
    }

    @Test
    void listDoesNotLeakTasksFromAnotherWorkspace() throws Exception {
        Workspace ws = newWorkspace(true);
        Workspace otherWs = newWorkspace(true);
        User editor = newUser("c3_scope_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        newWaitingTask(otherWs, "Foreign workspace task");

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace/tasks")
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(0));
    }

    @Test
    void listMasksJobPriceUsdForNonAdminMember() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("c2_mask_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        newWaitingTask(ws, "Priced task");

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace/tasks")
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].jobPriceUSD").doesNotExist());
    }

    /**
     * F05-F9. {@code framePassword}/{@code frameUsername} đã có test phủ ở tầng F04 (isOwner) —
     * {@code TaskListItemResponse} (C1) không có nhóm field frame trong DTO nên về mặt shape đã an
     * toàn, nhưng 4 field còn lại của A11 (frameNote/submissionFolder/clientFeedback/clientReview)
     * chưa có bằng chứng tự động. Assert trên JSON THÔ (không qua DTO Java) — nếu ai lỡ đổi C1 sang
     * trả {@code TaskResponse} thay vì {@code TaskListItemResponse} thì test này phải đỏ ngay, kể cả
     * khi không ai chủ động thêm field đó vào response builder.
     */
    @Test
    void listResponseNeverContainsFrameNoteOrSubmissionFolderOrClientFeedbackOrClientReview() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("f9_shape_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        taskRepository.save(Task.builder()
                .title("F9 sensitive fields").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0)
                .frameNote("frame note nội bộ").submissionFolder("https://drive/submission")
                .clientFeedback("khách phản hồi riêng tư").clientReview("5 sao")
                .build());

        String raw = mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace/tasks")
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andReturn().getResponse().getContentAsString();

        assertFalse(raw.contains("frameNote"), "raw JSON không được chứa key frameNote: " + raw);
        assertFalse(raw.contains("submissionFolder"), "raw JSON không được chứa key submissionFolder: " + raw);
        assertFalse(raw.contains("clientFeedback"), "raw JSON không được chứa key clientFeedback: " + raw);
        assertFalse(raw.contains("clientReview"), "raw JSON không được chứa key clientReview: " + raw);
    }

    @Test
    void listRejectsSoftDeletedWorkspace() throws Exception {
        Workspace ws = newWorkspace(true);
        ws.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.save(ws);
        User admin = newUser("c1_softdel_" + UUID.randomUUID());
        addMember(ws, admin, WorkspaceRole.ADMIN);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace/tasks")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));
    }

    // ---- D1: POST /tasks/{id}/claim ----

    @Test
    void claimingSucceeds_makesCallerAssignee_marketSourced_noAssignedBy() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("d1_happy_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = newWaitingTask(ws, "Claim me");

        String body = objectMapper.writeValueAsString(Map.of("version", 0));

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value(editor.getId()))
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.ASSIGNED))
                .andExpect(jsonPath("$.data.assignedById").doesNotExist());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(editor.getId(), reloaded.getAssigneeId());
        assertEquals(ClaimSource.MARKET, reloaded.getClaimSource());
        assertNull(reloaded.getAssignedById(), "A3: tự claim không phải tự giao cho mình");
        assertNotNull(reloaded.getClaimedAt());
        assertEquals(1, reloaded.getVersion());

        assertTrue(auditLines().contains("event=TASK_CLAIM"), auditLines());
    }

    @Test
    void claimingRevealsFramePasswordToTheNewOwner() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("d2_frame_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder()
                .title("Frame task").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0)
                .framePassword("s3cr3t").frameUsername("frame-acct").build());

        String body = objectMapper.writeValueAsString(Map.of("version", 0));

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.framePassword").value("s3cr3t"))
                .andExpect(jsonPath("$.data.frameUsername").value("frame-acct"));
    }

    @Test
    void claimingAnAlreadyClaimedTaskFails() throws Exception {
        Workspace ws = newWorkspace(true);
        User first = newUser("d1_first_" + UUID.randomUUID());
        User second = newUser("d1_second_" + UUID.randomUUID());
        addMember(ws, first, WorkspaceRole.MEMBER);
        addMember(ws, second, WorkspaceRole.MEMBER);
        Task task = newWaitingTask(ws, "Race target");

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(first))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk());

        // Editor scope: once claimed the task left the pool and is `first`'s — for another editor it no longer
        // exists (same 404 as a missing id), so the claim stops at the access guard.
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(second))
                        .contentType("application/json").content(body))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
        // An admin still sees it, and the claim CAS itself refuses an already-assigned task.
        User admin = newUser("d1_admin_" + UUID.randomUUID());
        addMember(ws, admin, WorkspaceRole.ADMIN);
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType("application/json").content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1140));
        assertEquals(first.getId(), taskRepository.findById(task.getId()).orElseThrow().getAssigneeId());
    }

    @Test
    void claimingAnArchivedTaskFailsEvenIfUnassigned() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("d1_archived_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder()
                .title("Archived but unassigned").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(true).version(0).build());

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1140));
    }

    @Test
    void claimingWhenMarketplaceIsClosedFails() throws Exception {
        Workspace ws = newWorkspace(false);
        User editor = newUser("d1_closed_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = newWaitingTask(ws, "Closed market");

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1139));
    }

    @Test
    void claimingIsBlockedForRankDEditor() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("d1_rankd_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = newWaitingTask(ws, "Rank D target");
        // MonthlyRank.entity không map "updatedAt" (stopgap read-only — module task không bao giờ ghi
        // bảng này, xem MonthlyRank.java) nhưng cột DB là NOT NULL không default ⇒ repository.save()
        // 500 ở đây (chỉ ở test, production không có path nào ghi bảng này). Insert thẳng qua JDBC để
        // né đúng phần entity cố ý không map, không sửa entity chỉ vì 1 test.
        // Payroll period round A: the rank row belongs to a period; the guard reads the workspace's newest LOCKED/CLOSED one.
        String periodId = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO \"PayrollPeriod\" (id, \"workspaceId\", name, status, \"lockedAt\") "
                + "VALUES (?, ?, 'August 2026', 'LOCKED', now())", periodId, ws.getId());
        jdbcTemplate.update(
                "INSERT INTO \"MonthlyRank\" (id, \"userId\", month, year, \"workspaceId\", rank, \"updatedAt\", \"payrollPeriodId\") " +
                        "VALUES (?, ?, ?, ?, ?, ?, now(), ?)",
                UUID.randomUUID().toString(), editor.getId(), 8, 2026, ws.getId(), "D", periodId);

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1132));
    }

    /**
     * A3: task claim từ chợ không có assignedById ⇒ mọi ADMIN/OWNER của workspace phải nhận được
     * TASK_CLAIMED (viết vào bảng Notification), khác hẳn F04-7 (im lặng bỏ qua).
     */
    /** Người nhận Notification do CHÍNH lần claim này sinh ra (lọc theo actorId, không đụng row test khác). */
    private java.util.Set<String> claimNotificationRecipients(String actorId) {
        return notificationRepository.findAll().stream()
                .filter(n -> NotificationType.TASK_CLAIMED.equals(n.getType()))
                .filter(n -> actorId.equals(n.getActorId()))
                .map(Notification::getUserId)
                .collect(java.util.stream.Collectors.toSet());
    }

    /**
     * A3(a): claim từ chợ để assignedById=null nên không có "người giao" hiển nhiên ⇒ báo cho MỌI
     * ADMIN/OWNER. Bản trước của test này chỉ assert HTTP 200 và không kiểm một Notification nào —
     * tên test hứa nhiều hơn thân test làm được. Nay assert đúng tập người nhận, cũng là cách chứng
     * minh việc chuyển sang @TransactionalEventListener(AFTER_COMMIT) vẫn gửi thật (listener chạy
     * đồng bộ ngay sau khi transaction claim commit, nên tới lúc mockMvc trả về là đã ghi xong).
     */
    @Test
    void claimingNotifiesEveryAdminAndOwnerOfTheWorkspace() throws Exception {
        Workspace ws = newWorkspace(true);
        User owner = newUser("d1_owner_" + UUID.randomUUID());
        User admin = newUser("d1_admin_" + UUID.randomUUID());
        User editor = newUser("d1_editor_" + UUID.randomUUID());
        addMember(ws, owner, WorkspaceRole.OWNER);
        addMember(ws, admin, WorkspaceRole.ADMIN);
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = newWaitingTask(ws, "Notify target");

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk());

        assertEquals(java.util.Set.of(owner.getId(), admin.getId()), claimNotificationRecipients(editor.getId()),
                "đúng OWNER + ADMIN nhận thông báo claim, không thừa không thiếu");
    }

    /**
     * Claim yêu cầu MEMBER+ nên một ADMIN cũng tự nhận task trên chợ được — và trước bản vá 2026-08-21
     * họ nhận luôn thông báo "task được nhận" về chính hành động của mình, vì notifyAdmins gửi cho mọi
     * ADMIN/OWNER mà không loại actorId (giá trị vốn đã được truyền vào sẵn, chỉ chưa ai dùng).
     */
    @Test
    void claimingDoesNotNotifyTheClaimantAboutTheirOwnClaim() throws Exception {
        Workspace ws = newWorkspace(true);
        User owner = newUser("d1_self_owner_" + UUID.randomUUID());
        User claimingAdmin = newUser("d1_self_admin_" + UUID.randomUUID());
        addMember(ws, owner, WorkspaceRole.OWNER);
        addMember(ws, claimingAdmin, WorkspaceRole.ADMIN);
        Task task = newWaitingTask(ws, "Self-claim target");

        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(claimingAdmin))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk());

        java.util.Set<String> recipients = claimNotificationRecipients(claimingAdmin.getId());
        assertEquals(java.util.Set.of(owner.getId()), recipients,
                "chỉ OWNER còn lại được báo — admin tự claim không tự gửi thông báo cho mình");
    }

    // ---- F05-F3: TOCTOU backstop trong chính câu UPDATE của casClaim ----

    /**
     * F05-F3. Service đọc {@code Workspace.marketplaceOpen} rồi mới gọi {@code casClaim} — 2 câu SQL
     * riêng, không atomic — nên về lý thuyết một {@code PATCH .../marketplace} đóng chợ đúng lúc lọt
     * vào giữa 2 câu đó vẫn có thể cho claim đi qua nếu service là tuyến phòng thủ duy nhất.
     * {@code casClaim} nay tự đọc lại {@code marketplaceOpen} bằng {@code EXISTS} ngay trong WHERE —
     * test này chứng minh tính atomic bằng cấu trúc câu SQL, không cần đua 2 thread thật: gọi thẳng
     * {@code taskRepository.casClaim(...)} (bỏ qua service) trên một task có ĐỦ cả 4 điều kiện còn lại
     * (version đúng, chưa có assignee, chưa archive, đúng status) nhưng workspace đã
     * {@code marketplaceOpen=false} sẵn trong DB — mô phỏng "chợ vừa đóng một nano-giây trước".
     */
    @Test
    void casClaimRejectsWhenMarketplaceClosed_evenWhenAllOtherFourConditionsAreSatisfied() {
        Workspace ws = newWorkspace(false);
        Task task = newWaitingTask(ws, "TOCTOU target");

        int updatedRows = taskRepository.casClaim(
                task.getId(),
                UUID.randomUUID().toString(),
                TaskStatusCatalog.ASSIGNED,
                ClaimSource.MARKET,
                java.time.LocalDateTime.now(),
                task.getVersion(),
                TaskStatusCatalog.WAITING_FOR_ASSIGN
        );

        assertEquals(0, updatedRows, "marketplaceOpen=false phải chặn claim ngay trong câu UPDATE, không chỉ ở tầng service");
        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertNull(reloaded.getAssigneeId(), "task không được có assignee sau lần casClaim bị chặn");
        assertEquals(0, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
    }

    /**
     * A7: 60 lần/giờ/user — request thứ 61 phải nhận 429 dù target là task nào (rate limit check nằm
     * TRƯỚC mọi lookup task, nên gọi lặp trên 1 task đã claim/không tồn tại vẫn tiêu hạn mức đúng).
     */
    @Test
    void claimExceedsRateLimit_returnsTooManyRequests() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("a7_rate_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        String randomTaskId = UUID.randomUUID().toString();
        String body = objectMapper.writeValueAsString(Map.of("version", 0));
        String token = bearerFor(editor);

        for (int i = 0; i < 60; i++) {
            mockMvc.perform(post("/api/v1/tasks/" + randomTaskId + "/claim")
                            .with(csrf()).header("Authorization", token)
                            .contentType("application/json").content(body))
                    .andExpect(status().isNotFound());
        }

        mockMvc.perform(post("/api/v1/tasks/" + randomTaskId + "/claim")
                        .with(csrf()).header("Authorization", token)
                        .contentType("application/json").content(body))
                .andExpect(status().isTooManyRequests());
    }

    /**
     * R5, vế D1 — vế C1 đã có {@code listExcludesAlreadyAssignedAndArchivedAndWrongStatusTasks}, nhưng
     * R5 đòi assert CẢ HAI: lọc khỏi danh sách là chưa đủ, vì gọi thẳng API với {@code taskId} biết
     * trước thì bỏ qua được danh sách. Row bệnh dựng đúng theo cơ chế R5 mô tả: xoá một {@code User}
     * làm {@code assigneeId} về NULL qua {@code ON DELETE SET NULL} mà KHÔNG đụng {@code status}, để
     * lại {@code assigneeId=null} + {@code status="Đang thực hiện"}. Đây cũng là test hành vi duy nhất
     * cho điều kiện {@code status} trong {@code casClaim} — bỏ nó đi thì task đang dở dang bị claim và
     * tụt ngược về "Nhận task".
     */
    @Test
    void claimingAnOrphanedInProgressTaskFails_evenThoughItHasNoAssignee() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("r5_d1_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task orphaned = taskRepository.save(Task.builder()
                .title("Orphaned in-progress").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.IN_PROGRESS).isArchived(false).version(0).build());

        // Editor scope: an unassigned task that isn't waiting for assignment isn't in the pool, so an editor doesn't
        // see it at all (404, like a missing id)...
        mockMvc.perform(post("/api/v1/tasks/" + orphaned.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
        // ...and the status condition of casClaim is pinned through an admin, who passes the guard.
        User admin = newUser("r5_d1_admin_" + UUID.randomUUID());
        addMember(ws, admin, WorkspaceRole.ADMIN);
        mockMvc.perform(post("/api/v1/tasks/" + orphaned.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1140));

        Task reloaded = taskRepository.findById(orphaned.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reloaded.getStatus(), "status không được tụt ngược về Nhận task");
        assertNull(reloaded.getAssigneeId(), "claim bị chặn thì không được gắn assignee");
        assertEquals(0, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
    }

    /**
     * Vế thứ hai của cùng {@code EXISTS} (thêm 2026-08-21): {@code w.status = ACTIVE}. Service gọi
     * {@code loadActiveWorkspace} ngay trước {@code casClaim} nhưng đó là read-then-write y hệt vế
     * {@code marketplaceOpen} mà F3 đã phải đưa vào câu UPDATE — soft-delete workspace chen vào đúng
     * khe giữa 2 câu SQL đó vẫn cho claim commit nếu service là tuyến duy nhất. Gọi thẳng repository
     * trên workspace {@code SOFT_DELETED} nhưng vẫn {@code marketplaceOpen=true}: nếu chỉ có vế
     * marketplaceOpen trong EXISTS thì row này lọt.
     */
    @Test
    void casClaimRejectsWhenWorkspaceIsNotActive_evenWithMarketplaceStillOpen() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        Workspace deletedWs = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED).marketplaceOpen(true).build());
        Task task = newWaitingTask(deletedWs, "Task in a soft-deleted workspace");

        int updatedRows = taskRepository.casClaim(
                task.getId(),
                UUID.randomUUID().toString(),
                TaskStatusCatalog.ASSIGNED,
                ClaimSource.MARKET,
                java.time.LocalDateTime.now(),
                task.getVersion(),
                TaskStatusCatalog.WAITING_FOR_ASSIGN
        );

        assertEquals(0, updatedRows, "workspace không ACTIVE phải chặn claim ngay trong câu UPDATE, không chỉ ở tầng service");
        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertNull(reloaded.getAssigneeId(), "task không được có assignee sau lần casClaim bị chặn");
        assertEquals(0, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
    }

    // ---- E1: POST /tasks/{taskId}/return — guard trạng thái (bổ sung sau review 2026-08-21) ----

    private Task claimedFromMarket(Workspace ws, User editor, String status, boolean isArchived) {
        return taskRepository.save(Task.builder()
                .title("Return guard task").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(status).assigneeId(editor.getId())
                .claimSource(ClaimSource.MARKET).claimedAt(java.time.LocalDateTime.now().minusMinutes(1))
                .isArchived(isArchived).version(0).build());
    }

    private int versionOf(String taskId) {
        return taskRepository.findById(taskId).orElseThrow().getVersion();
    }

    /**
     * Regression — kịch bản 1 của casReturn: admin huỷ task xen vào giữa cửa sổ 10 phút. Trước bản vá,
     * cả 3 guard của E1 vẫn pass (editor còn là assignee, claimSource vẫn MARKET, claimedAt vẫn trong
     * hạn) và casAssign chỉ so id+version nên UPDATE đi qua, đẻ ra row isArchived=true +
     * status="Đang đợi giao" — mất khỏi phiên chợ (lọc isArchived), mất khỏi getCancelledTasks (lọc
     * status), và restoreCancelledTask từ chối vì status không còn "Đã huỷ" ⇒ task không còn đường nào
     * chạm tới. Test đi trọn chuỗi qua HTTP thật để chứng minh chuỗi đó thực sự gọi được, rồi chốt
     * bằng chính phép khôi phục mà bug làm hỏng.
     */
    @Test
    void returningACancelledTaskIsRejected_soTheTaskStaysRestorable() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("e1_cancelled_" + UUID.randomUUID());
        User admin = newUser("e1_cancel_admin_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        addMember(ws, admin, WorkspaceRole.ADMIN);
        Task task = newWaitingTask(ws, "Claimed then cancelled");

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", versionOf(task.getId())))))
                .andExpect(status().isOk());

        // Admin huỷ task khi editor mới nhận được vài giây — version tăng, isArchived bật lên.
        mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of(
                                "status", TaskStatusCatalog.CANCELLED,
                                "version", versionOf(task.getId())))))
                .andExpect(status().isOk());

        // Editor đọc lại version MỚI (nên CAS version không cứu được) rồi bấm Hoàn task.
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/return")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", versionOf(task.getId())))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1143));

        Task afterReturn = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.CANCELLED, afterReturn.getStatus(), "task huỷ phải giữ nguyên status Đã huỷ");
        assertTrue(afterReturn.getIsArchived(), "task huỷ phải giữ nguyên isArchived=true");

        // Bằng chứng cuối: task vẫn khôi phục được — đúng thứ mà bug làm mất vĩnh viễn.
        // (E3 nhận version qua query param, không phải body — khác D1/E1.)
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .param("version", String.valueOf(versionOf(task.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.ASSIGNED));
    }

    /**
     * Regression — kịch bản 2 của casReturn: editor tự đẩy task đi hết đường nộp bài rồi mới trả về
     * chợ, tất cả trong 10 phút. TaskTransitionGuard.canTransition permissive và Revision không nằm
     * trong TERMINAL/CLIENT_FACING nên chính editor đi được chuỗi này. Trước bản vá, return thành công
     * ⇒ task quay lại phiên chợ ở "Đang đợi giao" NHƯNG productLink đã hoàn chỉnh: người claim tiếp
     * theo chỉ việc để admin hoàn tất và ăn wageVND của người làm thật.
     */
    @Test
    void returningATaskAlreadyDeliveredIsRejected_soFinishedWorkCannotBeRecycledIntoTheMarket() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("e1_delivered_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = newWaitingTask(ws, "Claimed then delivered");
        String token = bearerFor(editor);

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", token)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", versionOf(task.getId())))))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status")
                        .with(csrf()).header("Authorization", token)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of(
                                "status", TaskStatusCatalog.IN_PROGRESS,
                                "version", versionOf(task.getId())))))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status")
                        .with(csrf()).header("Authorization", token)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of(
                                "status", TaskStatusCatalog.REVISION,
                                "productLink", "https://drive.example.com/final-cut",
                                "version", versionOf(task.getId())))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/return")
                        .with(csrf()).header("Authorization", token)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", versionOf(task.getId())))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1143));

        Task afterReturn = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVISION, afterReturn.getStatus(), "task đã nộp bài phải ở lại Revision");
        assertEquals(editor.getId(), afterReturn.getAssigneeId(), "task đã nộp bài phải ở lại với chính editor đó");

        // Và nó tuyệt đối không được quay lại phiên chợ cho người khác nhặt.
        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace/tasks")
                        .header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(0));
    }

    /**
     * Spec v2 R3' (W1-B): "Đang đợi giao" không mang hạn chót — trả task về chợ gỡ người nhận VÀ xoá hạn trong cùng câu
     * casReturn. Claim thì giữ hạn của phiên chợ (không có người nào bị gỡ).
     */
    @Test
    void returningToTheMarketClearsTheDeadline_R3prime() throws Exception {
        Workspace ws = newWorkspace(true);
        User editor = newUser("e1_deadline_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        java.time.LocalDateTime deadline = java.time.LocalDateTime.of(2026, 11, 2, 17, 0);
        Task task = taskRepository.save(Task.builder()
                .title("Marketplace task with a due date").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).deadline(deadline).isArchived(false).version(0).build());

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", versionOf(task.getId())))))
                .andExpect(status().isOk());
        assertEquals(deadline, taskRepository.findById(task.getId()).orElseThrow().getDeadline(), "claim giữ hạn của phiên chợ");

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/return")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("version", versionOf(task.getId())))))
                .andExpect(status().isOk());

        Task returned = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, returned.getStatus());
        assertNull(returned.getAssigneeId());
        assertNull(returned.getDeadline(), "R3': về hàng đợi là không còn hạn chót");
    }

    /**
     * Backstop atomic, cùng khuôn {@code casClaimRejectsWhenMarketplaceClosed_...}: 2 guard mới không
     * được chỉ sống ở tầng service. Service đọc task rồi mới gọi UPDATE — 2 câu SQL riêng — nên một
     * lần huỷ/đổi status chen đúng vào khe giữa chúng vẫn lọt nếu WHERE không tự kiểm. Gọi thẳng
     * repository (bỏ qua service) trên 2 row thoả ĐỦ id + version + assigneeId.
     */
    @Test
    void casReturnRejectsArchivedOrMovedTask_evenWhenVersionAndAssigneeMatch() {
        Workspace ws = newWorkspace(true);
        User editor = newUser("e1_cas_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);

        Task archived = claimedFromMarket(ws, editor, TaskStatusCatalog.ASSIGNED, true);
        Task moved = claimedFromMarket(ws, editor, TaskStatusCatalog.IN_PROGRESS, false);

        for (Task target : java.util.List.of(archived, moved)) {
            int updatedRows = taskRepository.casReturn(
                    target.getId(),
                    TaskStatusCatalog.WAITING_FOR_ASSIGN,
                    ClaimSource.ADMIN,
                    editor.getId(),
                    TaskStatusCatalog.ASSIGNED,
                    target.getVersion()
            );

            assertEquals(0, updatedRows, "isArchived/status phải chặn return ngay trong câu UPDATE, không chỉ ở tầng service");
            Task reloaded = taskRepository.findById(target.getId()).orElseThrow();
            assertEquals(editor.getId(), reloaded.getAssigneeId(), "assignee không được xoá khi UPDATE khớp 0 row");
            assertEquals(0, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
        }
    }

    // ---- N3 (OPEN_ITEMS): test sinh ra từ mutation sweep 2026-08-29 ----
    //
    // Sweep vô hiệu từng điều kiện của casClaim/casReturn bằng `(X OR t.id IS NOT NULL)` rồi đòi
    // test đỏ. Mutant chứng-cho-harness (vô hiệu `t.id = :id`) ĐỎ, nên các mutant SỐNG dưới đây là
    // lỗ hổng thật của bộ test chứ không phải harness không chạy. Mỗi test ở đây dựng đúng một row
    // mà CHỈ điều kiện đang xét từ chối — mọi điều kiện còn lại đều thoả — nên nếu ai gỡ điều kiện
    // đó khỏi WHERE thì đúng test này đỏ, không phải test khác đỏ hộ.
    //
    // Gọi thẳng repository (bỏ qua service) là có chủ đích, cùng khuôn
    // casClaimRejectsWhenMarketplaceClosed_...: các guard này là lớp phòng thủ thứ hai, tồn tại
    // CHÍNH VÌ tầng service đọc-rồi-ghi bằng 2 câu SQL rời. Test qua service không chứng minh được
    // câu WHERE tự đứng vững.

    /**
     * Mutant C1 sống: vô hiệu `t.version = :expectedVersion` mà 44 test vẫn xanh. Điều kiện CAS lõi
     * — cái duy nhất chặn "đọc cùng version rồi cùng ghi" — hoá ra không test nào canh riêng: mọi
     * test đua khác đều bị `assigneeId IS NULL` chặn trước nên version không bao giờ là lý do thật.
     * Row ở đây thoả TẤT CẢ điều kiện khác (chưa assignee, chưa archive, đúng status, chợ mở,
     * workspace ACTIVE); chỉ version truyền vào là bản đã cũ — đúng cảnh task bị sửa (title/deadline)
     * xen giữa lúc editor đọc danh sách và lúc bấm claim.
     */
    @Test
    void casClaimRejectsAStaleVersion_evenWhenEveryOtherConditionIsSatisfied() {
        Workspace ws = newWorkspace(true);
        // Claimant phải là User CÓ THẬT. Nếu truyền một UUID bừa thì khi ai đó gỡ điều kiện đang xét,
        // câu UPDATE khớp row và ngã vào FK Task_assigneeId_fkey — test vẫn đỏ, nhưng đỏ vì lỗi FK chứ
        // không phải vì khẳng định của chính nó, và dòng assert bên dưới không bao giờ được chạy.
        User claimant = newUser("n3_claim_stale_" + UUID.randomUUID());
        addMember(ws, claimant, WorkspaceRole.MEMBER);
        Task task = newWaitingTask(ws, "Stale version target");
        int versionEditorSaw = task.getVersion();

        // Ai đó sửa task sau khi editor đọc danh sách. `version` là cột THỦ CÔNG (Task cố ý không
        // dùng @jakarta.persistence.Version — xem javadoc ở entity), nên phải tự tăng đúng như mọi
        // câu update thật của repo làm; saveAndFlush() một mình sẽ KHÔNG tăng hộ.
        task.setTitle("Đổi tên sau khi editor đã đọc");
        task.setVersion(versionEditorSaw + 1);
        taskRepository.saveAndFlush(task);
        int versionNow = versionOf(task.getId());
        assertNotEquals(versionEditorSaw, versionNow, "tiền đề của test: lần sửa phải làm tăng version");

        int updatedRows = taskRepository.casClaim(
                task.getId(),
                claimant.getId(),
                TaskStatusCatalog.ASSIGNED,
                ClaimSource.MARKET,
                java.time.LocalDateTime.now(),
                versionEditorSaw,
                TaskStatusCatalog.WAITING_FOR_ASSIGN
        );

        assertEquals(0, updatedRows, "version cũ phải chặn claim ngay trong câu UPDATE — đây là CAS lõi");
        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertNull(reloaded.getAssigneeId(), "task không được có assignee sau lần casClaim bị chặn");
        assertEquals(versionNow, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
    }

    /**
     * Mutant C2 sống: vô hiệu `t.assigneeId IS NULL` mà 44 test vẫn xanh. Comment của casClaim nói
     * điều kiện này để chặn "task đã có người nhận KỂ CẢ path quên tăng version" — nhưng chưa test
     * nào dựng đúng row đó, vì task có assignee trong mọi test khác đều mang status "Nhận task", tức
     * bị `t.status = :expectedStatus` chặn trước.
     *
     * Row ở đây là hình dạng lệch mà R5 mô tả: có assigneeId nhưng status vẫn "Đang đợi giao" (di sản
     * hệ cũ, hoặc một path ghi assignee mà quên đổi status). Nếu chỉ còn `status` canh cửa thì row
     * này claim được, và người claim mới ghi đè lên assignee đang có — mất dấu người đang làm.
     */
    @Test
    void casClaimRejectsATaskThatAlreadyHasAnAssignee_evenWhenItsStatusStillSaysWaiting() {
        Workspace ws = newWorkspace(true);
        User incumbent = newUser("n3_incumbent_" + UUID.randomUUID());
        // Xem ghi chú "claimant phải là User CÓ THẬT" ở test stale-version ngay trên.
        User newcomer = newUser("n3_newcomer_" + UUID.randomUUID());
        addMember(ws, newcomer, WorkspaceRole.MEMBER);
        Task drifted = taskRepository.save(Task.builder()
                .title("Có assignee nhưng status vẫn Đang đợi giao")
                .workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .assigneeId(incumbent.getId())
                .isArchived(false).version(0).build());

        int updatedRows = taskRepository.casClaim(
                drifted.getId(),
                newcomer.getId(),
                TaskStatusCatalog.ASSIGNED,
                ClaimSource.MARKET,
                java.time.LocalDateTime.now(),
                drifted.getVersion(),
                TaskStatusCatalog.WAITING_FOR_ASSIGN
        );

        assertEquals(0, updatedRows, "assigneeId IS NULL phải tự chặn được, không cậy vào status");
        Task reloaded = taskRepository.findById(drifted.getId()).orElseThrow();
        assertEquals(incumbent.getId(), reloaded.getAssigneeId(), "không được ghi đè assignee đang có");
        assertEquals(0, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
    }

    /**
     * Mutant R1 sống: vô hiệu `t.version = :expectedVersion` trong casReturn mà 44 test vẫn xanh.
     * casReturnRejectsArchivedOrMovedTask_... đã canh isArchived/status, nhưng nó truyền version
     * ĐÚNG nên không nói gì về version; còn 3 test cửa sổ 10 phút thì dừng ở tầng service.
     * Row ở đây thoả tất cả: đúng assignee, chưa archive, status "Nhận task" — chỉ version là bản cũ,
     * đúng cảnh admin sửa task xen vào giữa lúc editor bấm return.
     */
    @Test
    void casReturnRejectsAStaleVersion_evenWhenAssigneeAndStatusStillMatch() {
        Workspace ws = newWorkspace(true);
        User editor = newUser("n3_ret_stale_" + UUID.randomUUID());
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = claimedFromMarket(ws, editor, TaskStatusCatalog.ASSIGNED, false);
        int versionEditorSaw = task.getVersion();

        task.setTitle("Admin sửa xen vào giữa");
        task.setVersion(versionEditorSaw + 1);
        taskRepository.saveAndFlush(task);

        int updatedRows = taskRepository.casReturn(
                task.getId(),
                TaskStatusCatalog.WAITING_FOR_ASSIGN,
                ClaimSource.ADMIN,
                editor.getId(),
                TaskStatusCatalog.ASSIGNED,
                versionEditorSaw
        );

        assertEquals(0, updatedRows, "version cũ phải chặn return ngay trong câu UPDATE");
        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(editor.getId(), reloaded.getAssigneeId(), "assignee không được xoá khi UPDATE khớp 0 row");
        assertEquals(versionEditorSaw + 1, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
    }

    /**
     * Mutant R2 sống: vô hiệu `t.assigneeId = :expectedAssigneeId` trong casReturn mà 44 test vẫn
     * xanh. Đây đúng là điều kiện mà comment của casReturn nói được đưa VÀO WHERE có chủ đích, thay
     * cho ghi chú cũ của A4 ("guard caller phải là assignee nằm NGOÀI CAS, version tự lo hộ" — "đúng
     * nhưng mong manh") — nhưng chưa test nào chứng minh nó tự đứng được: các test IDOR của E1 đều bị
     * guard ở tầng service chặn trước khi chạm tới câu UPDATE.
     *
     * Row ở đây thoả TẤT CẢ điều kiện khác (đúng version, chưa archive, status "Nhận task"); chỉ
     * assignee thật là người khác. Nếu điều kiện này biến mất thì editor A trả được task của editor B
     * và ném nó ngược vào phiên chợ.
     */
    @Test
    void casReturnRejectsSomebodyElsesTask_evenWhenVersionAndStatusMatch() {
        Workspace ws = newWorkspace(true);
        User owner = newUser("n3_ret_owner_" + UUID.randomUUID());
        User intruder = newUser("n3_ret_intruder_" + UUID.randomUUID());
        addMember(ws, owner, WorkspaceRole.MEMBER);
        addMember(ws, intruder, WorkspaceRole.MEMBER);
        Task task = claimedFromMarket(ws, owner, TaskStatusCatalog.ASSIGNED, false);

        int updatedRows = taskRepository.casReturn(
                task.getId(),
                TaskStatusCatalog.WAITING_FOR_ASSIGN,
                ClaimSource.ADMIN,
                intruder.getId(),
                TaskStatusCatalog.ASSIGNED,
                task.getVersion()
        );

        assertEquals(0, updatedRows, "assigneeId phải tự chặn được trong câu UPDATE, không cậy vào guard ở service");
        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(owner.getId(), reloaded.getAssigneeId(), "task phải còn nguyên assignee thật");
        assertEquals(TaskStatusCatalog.ASSIGNED, reloaded.getStatus(), "status không được đổi khi UPDATE khớp 0 row");
        assertEquals(0, reloaded.getVersion(), "version không được tăng khi UPDATE khớp 0 row");
    }
}
