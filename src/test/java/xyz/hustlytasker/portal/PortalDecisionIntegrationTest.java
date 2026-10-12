package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F09 Giai đoạn C, cụm 2/3 (msg#14-33) — khách duyệt / yêu cầu chỉnh sửa qua HTTP thật.
 *
 * <p>Spec v2 (W1-B) rewrote what the decisions DO: Approve never completes a task (V8, §9.5, §16, AC14-AC16 — it used to move
 * A5 → Hoàn tất and lock the editor's pay); Request changes follows V5 under C2 (A5 → A6, AC10; A6/A7 stay, AC11; another
 * status → Revision with the deadline kept, AC12; Hoàn tất keeps status and pay but stores the note, R1/AC17). Every
 * decision writes one status-history row and tells the editor + managers. Tests that pinned the old behaviour were replaced:
 * {@code approvingAReviewA5TaskFlipsStatusAndClientReviewAtomically} (A5 → Hoàn tất),
 * {@code requestingChangesSetsRevisionAndStoresSanitizedFeedback} (A5 → Revision, deadline cleared) and
 * {@code requestingChangesOnAnAlreadyApprovedTaskIsRejected} (Hoàn tất rejected, note lost).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalDecisionIntegrationTest {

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
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtUtil jwtUtil;

    private static final String BASE = "/api/v1/portal/share/";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 11, 20, 17, 0);

    private static String isolatedIp() {
        return "203.0.113." + (1 + new java.util.Random().nextInt(250));
    }

    private Integer newClient(String profileId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private String newLink(Integer clientId, String profileId, boolean canApprove) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId)
                .canApprove(canApprove)
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    private User newMember(Workspace ws, String tag, WorkspaceRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    /** A task with no editor and no assigner — enough for the guard tests. */
    private Task newTask(String workspaceId, Integer clientId, String status, String clientReview, boolean archived) {
        return taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(status)
                .clientReview(clientReview)
                .isArchived(archived)
                .workspaceId(workspaceId)
                .clientId(clientId)
                .build());
    }

    /** A task as the review flow leaves it: an editor, the manager who assigned it, a deadline. */
    private Task sentTask(Fixture f, String status, String clientReview) {
        return taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(status)
                .clientReview(clientReview)
                .isArchived(false)
                .workspaceId(f.workspace().getId())
                .profileId(f.profile().getId())
                .clientId(f.client())
                .assigneeId(f.editor().getId())
                .assignedById(f.manager().getId())
                .deadline(DEADLINE)
                .build());
    }

    private record Fixture(Profile profile, Workspace workspace, Integer client, String token, User editor, User manager) {
    }

    private Fixture newFixture() {
        return newFixture(true);
    }

    private Fixture newFixture(boolean canApprove) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        // V5 (Request changes moves A5 to A6) runs under C2 — off by default since V70 (owner decision 2026-10-04).
        AutomationSwitchesFixture.coreOn(workspaceSettingsRepository, ws.getId());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId(), canApprove);
        User editor = newMember(ws, "portal_editor", WorkspaceRole.MEMBER);
        User manager = newMember(ws, "portal_manager", WorkspaceRole.ADMIN);
        return new Fixture(profile, ws, client, token, editor, manager);
    }

    private ResultActions approve(Fixture f, Task task) throws Exception {
        return mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/approve")
                .header("X-Forwarded-For", isolatedIp()));
    }

    private ResultActions requestChanges(Fixture f, Task task, String feedback) throws Exception {
        return mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/request-changes")
                .header("X-Forwarded-For", isolatedIp())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"feedback\":\"" + feedback + "\"}"));
    }

    private Map<String, Object> onlyHistoryRow(Task task) {
        return jdbc.queryForMap("SELECT \"fromStatus\", \"toStatus\", \"trigger\", \"switchCode\", \"actorType\", "
                + "\"actorName\", outcome, \"skipReason\" FROM \"TaskStatusHistory\" WHERE \"taskId\" = ?", task.getId());
    }

    private String clientName(Fixture f) {
        return jdbc.queryForObject("SELECT name FROM \"Client\" WHERE id = ?", String.class, f.client());
    }

    /** userId → body of the notices about this task (written after commit, so present once the request returned). */
    private Map<String, String> noticesAbout(Task task) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT \"userId\", body FROM \"Notification\" WHERE \"taskId\" = ?", task.getId());
        assertEquals(rows.size(), rows.stream().map(r -> r.get("userId")).distinct().count(), "one notice per person");
        return rows.stream().collect(Collectors.toMap(r -> (String) r.get("userId"), r -> (String) r.get("body")));
    }

    // ---- Approve (V8) -----------------------------------------------------------------------------

    @Test
    void approvingAnA5TaskRecordsTheDecisionButNeverCompletesIt_V8_AC14() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "AWAITING");

        approve(f, task).andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A5, reloaded.getStatus(), "V8/§16: a client's approval never completes a task");
        assertEquals("APPROVED", reloaded.getClientReview());
        assertNotNull(reloaded.getClientReviewedAt());
        assertEquals(DEADLINE, reloaded.getDeadline(), "no Hoàn tất, so the deadline stays (R3')");
        assertEquals(task.getVersion() + 1, reloaded.getVersion());

        // §14: one row, by the client's name — a decision recorded, the task kept at A5 for an admin.
        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("SKIPPED", row.get("outcome"));
        assertEquals("ALREADY_IN_STATE", row.get("skipReason"));
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.get("fromStatus"));
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.get("toStatus"));
        assertEquals("PORTAL", row.get("trigger"));
        assertEquals("CLIENT", row.get("actorType"));
        assertEquals(clientName(f), row.get("actorName"));

        // §9.5/§11: editor + manager, "open the task to confirm Hoàn tất".
        Map<String, String> notices = noticesAbout(task);
        assertEquals(Set.of(f.editor().getId(), f.manager().getId()), notices.keySet());
        // 11-9 (W5-A, English): the approval never completes the task — the manager is asked to.
        assertTrue(notices.get(f.manager().getId()).endsWith("Open the task to mark it Completed."), notices.toString());
        assertTrue(notices.get(f.manager().getId()).contains(" approved ") && notices.get(f.manager().getId()).contains("in the client portal"),
                notices.toString());
    }

    /**
     * AC14 → AC16 on the portal path (W1 fix): the client approves in the portal (no file is stamped — the portal
     * approves the task), then the admin confirms Hoàn tất from the review page. That button used to demand an asset
     * stamped approved and refused every portal-approved task (1289).
     */
    @Test
    void anAdminConfirmsHoanTatAfterThePortalApproval_AC16() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        approve(f, task).andExpect(status().isOk());

        User user = f.manager();
        mockMvc.perform(post("/api/v1/review/tasks/" + task.getId() + "/confirm-complete")
                        .with(csrf())
                        .header("Authorization", "Bearer "
                                + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.COMPLETED));

        Task completed = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.COMPLETED, completed.getStatus());
        assertNull(completed.getDeadline(), "R3': Hoàn tất clears the deadline");
        assertEquals("APPROVED", completed.getClientReview());
    }

    /**
     * VQ-26 (QA R1, 2026-10-03): the portal approval used to move A5 straight to Hoàn tất, which put the task in the
     * editor's completed pay with no admin. Now the pay does not move on the client's click — no completion stamp, not in
     * the completed sum payroll reads (SALARY_COMPLETED = Hoàn tất only, R10) — and moves only when an admin confirms.
     */
    @Test
    void vq26_aPortalApprovalLeavesTheEditorsPayUntouchedUntilAnAdminConfirmsHoanTat() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        java.math.BigDecimal wage = new java.math.BigDecimal("500000");
        jdbc.update("UPDATE \"Task\" SET value = ? WHERE id = ?", wage, task.getId());

        approve(f, task).andExpect(status().isOk());

        Task approved = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A5, approved.getStatus());
        assertEquals("APPROVED", approved.getClientReview());
        assertNull(approved.getCompletedAt(), "no completion stamp from a client's click");
        assertTrue(taskRepository.sumValueByAssigneeIdForStatuses(f.workspace().getId(), TaskStatusCatalog.SALARY_COMPLETED)
                        .stream().noneMatch(r -> f.editor().getId().equals(r.getAssigneeId())),
                "the editor's completed pay does not count a task only the client approved");

        // The admin confirms Hoàn tất: only now does the task count as completed pay.
        User admin = f.manager();
        mockMvc.perform(post("/api/v1/review/tasks/" + task.getId() + "/confirm-complete")
                        .with(csrf())
                        .header("Authorization", "Bearer "
                                + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.COMPLETED));
        assertNotNull(taskRepository.findById(task.getId()).orElseThrow().getCompletedAt());
        TaskRepository.AssigneeRevenueProjection pay = taskRepository
                .sumValueByAssigneeIdForStatuses(f.workspace().getId(), TaskStatusCatalog.SALARY_COMPLETED).stream()
                .filter(r -> f.editor().getId().equals(r.getAssigneeId())).findFirst().orElseThrow();
        assertEquals(0, wage.compareTo(pay.getTotalValue()));
        assertEquals(1L, pay.getTaskCount());
    }

    /** Without the client's approval (portal or link) the admin's Hoàn tất button still refuses (1289). */
    @Test
    void confirmingHoanTatWithoutAnyClientApprovalIsStillRefused() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "AWAITING");

        User user = f.manager();
        mockMvc.perform(post("/api/v1/review/tasks/" + task.getId() + "/confirm-complete")
                        .with(csrf())
                        .header("Authorization", "Bearer "
                                + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1289));
        assertEquals(TaskStatusCatalog.REVIEW_A5, taskRepository.findById(task.getId()).orElseThrow().getStatus());
    }

    @Test
    void approvingATaskAlreadyCompletedIsRejectedAsAlreadyApproved() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.COMPLETED, null, false);

        approve(f, task)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1174));
    }

    @Test
    void approvingTwiceIsRejectedAsAlreadyApprovedAndChangesNothing() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "APPROVED");

        approve(f, task)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1174));
        assertEquals(task.getVersion(), taskRepository.findById(task.getId()).orElseThrow().getVersion());
    }

    @Test
    void approvingATaskStillInAnInternalPhaseIsRejectedAsNotAwaitingReview() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A3, null, false);

        approve(f, task)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1175));
    }

    /** The portal's own decision set ({@code PortalDerive.DECISION_STATUSES}) — Approve is offered at A5 only (§12). */
    @Test
    void approvingOutsideA5IsRejectedEvenInsideTheClientRound() throws Exception {
        Fixture f = newFixture();
        for (String status : List.of(TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7)) {
            Task task = sentTask(f, status, "CHANGES");
            approve(f, task)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value(1175));
        }
    }

    @Test
    void approvingATaskOutsideScopeReturnsTheSameUniformErrorAsABadToken() throws Exception {
        Fixture f = newFixture();
        // Task thuộc client KHÁC trong cùng profile — vẫn phải ngoài phạm vi của link.
        Integer otherClient = newClient(f.profile().getId());
        Task foreign = newTask(f.workspace().getId(), otherClient, TaskStatusCatalog.REVIEW_A5, null, false);

        approve(f, foreign)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    @Test
    void aLinkWithCanApproveFalseClosesBothApproveAndRequestChanges() throws Exception {
        Fixture f = newFixture(false);
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        approve(f, task)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
        requestChanges(f, task, "sửa lại phần đầu")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    /** Atomic backstop, cùng khuôn F05-F3: gọi thẳng CAS với version cũ để chứng minh 0 dòng. */
    @Test
    void theApproveCasRejectsAStaleVersionEvenWhenEveryOtherGuardWouldPass() {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        int updated = taskRepository.casApproveByClient(
                task.getId(), "APPROVED", LocalDateTime.now(), task.getVersion() + 99, TaskStatusCatalog.REVIEW_A5);

        assertEquals(0, updated);
    }

    // ---- Request changes (V5, C2) -------------------------------------------------------------------

    @Test
    void requestingChangesOnA5MovesToA6KeepsTheDeadlineAndStoresSanitizedFeedback_V5_AC10() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "AWAITING");

        requestChanges(f, task, "<b>sửa</b> phần mở đầu").andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A6, reloaded.getStatus());
        assertEquals("CHANGES", reloaded.getClientReview());
        assertNotNull(reloaded.getClientReviewedAt());
        assertEquals(DEADLINE, reloaded.getDeadline(), "R3': the client round keeps the deadline");
        // HTML phải được escape trước khi ghi DB (PortalTextSanitizer), không phải strip.
        assertEquals("&lt;b&gt;sửa&lt;/b&gt; phần mở đầu", reloaded.getClientFeedback());

        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("CHANGED", row.get("outcome"));
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.get("fromStatus"));
        assertEquals(TaskStatusCatalog.REVIEW_A6, row.get("toStatus"));
        assertEquals("PORTAL", row.get("trigger"));
        assertEquals("C2", row.get("switchCode"));
        assertEquals("CLIENT", row.get("actorType"));
        assertEquals(clientName(f), row.get("actorName"));

        assertEquals(Set.of(f.editor().getId(), f.manager().getId()), noticesAbout(task).keySet());
        // 11-8 (W5-A, English): where V5 took the task.
        assertTrue(noticesAbout(task).get(f.manager().getId()).endsWith("The task moved to Client requested changes."),
                noticesAbout(task).toString());
    }

    @Test
    void requestingChangesAgainAtA6KeepsA6ButStoresTheNoteAndTellsTheManager_AC11() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A6, "CHANGES");

        requestChanges(f, task, "thêm một chỗ nữa").andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A6, reloaded.getStatus());
        assertEquals("thêm một chỗ nữa", reloaded.getClientFeedback());
        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("SKIPPED", row.get("outcome"));
        assertEquals("ALREADY_IN_STATE", row.get("skipReason"));
        assertTrue(noticesAbout(task).containsKey(f.manager().getId()));
    }

    @Test
    void requestingChangesAtA7NeverRollsTheTaskBack() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A7, "CHANGES");

        requestChanges(f, task, "vẫn chưa ổn").andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.REVIEW_A7, taskRepository.findById(task.getId()).orElseThrow().getStatus());
        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("SKIPPED", row.get("outcome"));
        assertEquals("NOT_A_VALID_PREDECESSOR", row.get("skipReason"));
        assertEquals(TaskStatusCatalog.REVIEW_A6, row.get("toStatus"));
    }

    /** AC12 — the manager moved a sent task out of A5 by hand; the client's request reopens it as Revision, deadline kept. */
    @Test
    void requestingChangesOnATaskTheManagerMovedElsewhereGoesToRevisionKeepingTheDeadline_AC12() throws Exception {
        Fixture f = newFixture();
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A2, "AWAITING");

        requestChanges(f, task, "đổi nhạc nền").andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVISION, reloaded.getStatus());
        assertEquals(DEADLINE, reloaded.getDeadline(), "AC12: Revision keeps the deadline (was cleared before spec v2)");
        assertEquals("CHANGES", reloaded.getClientReview());
        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("CHANGED", row.get("outcome"));
        assertEquals(TaskStatusCatalog.REVISION, row.get("toStatus"));
    }

    /** R1/AC17 — a live link after Hoàn tất: the note is kept and the manager told; status, pay and client mark unchanged. */
    @Test
    void requestingChangesOnACompletedTaskStoresTheNoteButChangesNeitherStatusNorPay_R1_AC17() throws Exception {
        Fixture f = newFixture();
        Task task = taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID()).status(TaskStatusCatalog.COMPLETED).clientReview("APPROVED")
                .isArchived(false).workspaceId(f.workspace().getId()).profileId(f.profile().getId()).clientId(f.client())
                .assigneeId(f.editor().getId()).assignedById(f.manager().getId()).build());

        requestChanges(f, task, "sửa lỗi chính tả ở cuối").andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.COMPLETED, reloaded.getStatus(), "R1: no automatic reopen of a closed task");
        assertEquals("APPROVED", reloaded.getClientReview());
        assertEquals("sửa lỗi chính tả ở cuối", reloaded.getClientFeedback());
        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("SKIPPED", row.get("outcome"));
        assertEquals("TASK_CLOSED", row.get("skipReason"));
        assertTrue(noticesAbout(task).containsKey(f.manager().getId()));
    }

    /** §7.4 C2 off: the note is kept and the staff told, the client mark says CHANGES, the task does not move. */
    @Test
    void requestingChangesWithC2OffStoresTheNoteButDoesNotMoveTheTask() throws Exception {
        Fixture f = newFixture();
        workspaceSettingsRepository.save(WorkspaceSettings.builder()
                .workspaceId(f.workspace().getId()).moveOnClientChanges(false).build());
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "AWAITING");

        requestChanges(f, task, "cắt ngắn lại").andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A5, reloaded.getStatus());
        assertEquals("CHANGES", reloaded.getClientReview());
        assertEquals("cắt ngắn lại", reloaded.getClientFeedback());
        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("SKIPPED", row.get("outcome"));
        assertEquals("SWITCH_OFF", row.get("skipReason"));
        assertEquals("C2", row.get("switchCode"));
        assertEquals(TaskStatusCatalog.REVIEW_A6, row.get("toStatus"));
        assertEquals(Set.of(f.editor().getId(), f.manager().getId()), noticesAbout(task).keySet());
    }

    /** Owner decision 2026-10-04 (V70): no settings row = C2 off — the portal's Request changes moves nothing either. */
    @Test
    void v70_requestingChangesWithNoSettingsRowDoesNotMoveTheTask() throws Exception {
        Fixture f = newFixture();
        workspaceSettingsRepository.deleteById(f.workspace().getId());
        Task task = sentTask(f, TaskStatusCatalog.REVIEW_A5, "AWAITING");

        requestChanges(f, task, "cắt ngắn lại").andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A5, reloaded.getStatus());
        assertEquals("CHANGES", reloaded.getClientReview());
        Map<String, Object> row = onlyHistoryRow(task);
        assertEquals("SKIPPED", row.get("outcome"));
        assertEquals("SWITCH_OFF", row.get("skipReason"));
        assertEquals("C2", row.get("switchCode"));
        assertEquals(TaskStatusCatalog.REVIEW_A6, row.get("toStatus"));
        assertEquals(Set.of(f.editor().getId(), f.manager().getId()), noticesAbout(task).keySet());
        assertTrue(workspaceSettingsRepository.findById(f.workspace().getId()).isEmpty());
    }

    /** R4 — a sent task an admin returned to the queue has nobody to revise it: the note is kept, the task stays queued. */
    @Test
    void requestingChangesOnAQueuedTaskKeepsItInTheQueue_R4() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.WAITING_FOR_ASSIGN, "AWAITING", false);

        requestChanges(f, task, "làm lại").andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, reloaded.getStatus());
        assertNull(reloaded.getAssigneeId());
        assertEquals("NOT_A_VALID_PREDECESSOR", onlyHistoryRow(task).get("skipReason"));
    }

    @Test
    void feedbackThatIsOnlyControlCharactersIsRejectedAfterSanitizeEvenThoughNotBlankRaw() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        // " " không phải whitespace theo Character.isWhitespace nên @NotBlank cho qua — nhưng
        // sanitizeClientText coi nó là ký tự điều khiển và xoá sạch, còn lại chuỗi rỗng.
        requestChanges(f, task, "\\u0000\\u0000\\u0000")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1176));
    }

    /** §9.3 — only a task the agency put in front of the client takes a decision; a Hoàn tất never sent keeps msg#19. */
    @Test
    void requestingChangesOnACompletedTaskThatWasNeverSentIsRejectedAsAlreadyApproved() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.COMPLETED, null, false);

        requestChanges(f, task, "sửa lại")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1174));
    }

    /** §9.3 + R5 — a new cut revoked the link (clientReview cleared, back to A2): the client can no longer decide on it. */
    @Test
    void requestingChangesOnAnInternalTaskNotSentToTheClientIsRejected() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A2, null, false);

        requestChanges(f, task, "sửa lại")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1175));
        assertNull(taskRepository.findById(task.getId()).orElseThrow().getClientFeedback());
    }

    /** §9.3 "Task chưa huỷ, chưa lưu trữ" and R9 — a cancelled task takes no decision, even one the client acted on before. */
    @Test
    void requestingChangesOnACancelledTaskIsRejected() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.CANCELLED, "CHANGES", true);

        requestChanges(f, task, "sửa lại")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1175));
    }
}
