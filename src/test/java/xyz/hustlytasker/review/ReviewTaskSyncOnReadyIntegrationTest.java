package xyz.hustlytasker.review;

import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.media.MuxSignatureVerifier;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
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
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec v2 §9.1 (W1, decision 2026-10-03 — VX-E08 superseded): a ready cut moves the task (V1/E1/E1b under C1), a new cut
 * while the client holds the link revokes it (V7, always on), the manager is told after commit, replays do nothing.
 *
 * <p>Đi đúng đường người dùng: {@code task-upload/initiate} → R2 → {@code complete} → webhook Mux đã ký bằng
 * verifier thật → listener bền → Task. Không mock {@code TaskSyncService}, không gọi service trực tiếp — một
 * test gọi thẳng {@code syncTaskOnVersionReady} sẽ xanh cả khi chẳng ai phát sự kiện, đúng cái lỗ {@code RV-1}.
 *
 * <p><b>Chờ listener:</b> ca "không có gì được đổi" không chờ được bằng điều kiện dương, nên chờ bản ghi
 * {@code event_publication} của chính version đó có {@code completion_date} — tức listener ĐÃ chạy xong và
 * quyết định không làm gì, không phải chưa kịp chạy.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewTaskSyncOnReadyIntegrationTest {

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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private WebhookEventRepository webhookEventRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private FakeMuxService fakeMuxService;
    @Autowired private MuxSignatureVerifier signatureVerifier;
    @Autowired private TaskSyncService taskSyncService;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private ReviewCommentRepository commentRepository;

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
        fakeMuxService.reset();
    }

    // ================================================================================ §9.1 C1: V1 / E1 / E1b

    /**
     * AC1 (spec v2, decision 2026-10-03 — replaces VX-E08): a ready cut moves Đang thực hiện to A2 by itself. The editor
     * hears "v1 ready", the assigning manager hears the move (in-app + email), the deadline stays (R3'), and the history
     * row names C1 and the version.
     */
    @Test
    void ac1_aReadyVideoMovesAnInProgressTaskToInternalReviewAndTellsTheManager() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        LocalDateTime deadline = LocalDateTime.now().plusDays(2).withNano(0);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, deadline);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "cut.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);

        Task moved = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, moved.getStatus());
        assertEquals(deadline, moved.getDeadline(), "R3': A2 keeps the deadline");
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        TaskStatusHistory row = history.get(0);
        assertEquals(TaskStatusHistory.Outcome.CHANGED, row.getOutcome());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, row.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A2, row.getToStatus());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, row.getTrigger());
        assertEquals(TaskStatusHistory.SwitchCode.C1, row.getSwitchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, row.getActorType());
        assertEquals(editor.getId(), row.getChangedByUserId());
        assertEquals(versionId, row.getVersionId());
        assertEquals(1, row.getVersionNumber());

        // The manager who assigned it: one notice, by email too (the email gate claimed it), the editor as actor.
        awaitUntil("manager được báo", () -> statusChangedFor(manager).size() == 1);
        Notification notification = statusChangedFor(manager).get(0);
        assertEquals("Task moved to Submitted for review", notification.getTitle());
        assertEquals(task.getId(), notification.getTaskId());
        assertEquals(editor.getId(), notification.getActorId());
        assertNotNull(notification.getEmailSentAt(), "§11: app + email for the manager");
        // The editor (uploader) only hears "v1 ready".
        assertTrue(statusChangedFor(editor).isEmpty());
        awaitUntil("người up được báo bản sẵn sàng", () -> readyNoticesFor(editor).size() == 1);
        assertEquals("Version 1 is ready for review", readyNoticesFor(editor).get(0).getTitle());
    }

    @Test
    void withoutAnAssigningManagerEveryWorkspaceAdminIsToldExceptTheUploader() throws Exception {
        Workspace workspace = newWorkspace();
        User owner = newUser("owner");
        addMember(workspace, owner, WorkspaceRole.OWNER);
        User otherAdmin = newUser("admin");
        addMember(workspace, otherAdmin, WorkspaceRole.ADMIN);
        User member = newUser("member");
        addMember(workspace, member, WorkspaceRole.MEMBER);
        // Người up tự là ADMIN: nằm trong tập dự phòng nhưng phải bị loại.
        User editorAdmin = newUser("editor-admin");
        addMember(workspace, editorAdmin, WorkspaceRole.ADMIN);
        Task task = newTask(workspace, editorAdmin, null, TaskStatusCatalog.IN_PROGRESS, null);

        String versionId = uploadTaskVideoUntilProcessing(editorAdmin, workspace, task, "fallback.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        // Written after the listener's transaction commits — wait for it, don't read at once.
        awaitUntil("owner được báo", () -> statusChangedFor(owner).size() == 1);
        awaitUntil("admin kia được báo", () -> statusChangedFor(otherAdmin).size() == 1);
        assertTrue(statusChangedFor(member).isEmpty(), "MEMBER không phải manager");
        assertTrue(statusChangedFor(editorAdmin).isEmpty(), "người up bị loại kể cả khi là ADMIN");
    }

    /** AC3 / E1: a cut ready while the editor never pressed Start — Quá hạn, the manager told, no A2. */
    @Test
    void ac3_aCutReadyBeforeStartPutsTheTaskOverdueAndTellsTheManager() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        LocalDateTime deadline = LocalDateTime.now().plusDays(3).withNano(0);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.ASSIGNED, deadline);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "early.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);

        assertEquals(TaskStatusCatalog.OVERDUE, reload(task).getStatus());
        assertEquals(deadline, reload(task).getDeadline());
        TaskStatusHistory row = lastHistory(task);
        assertEquals(TaskStatusCatalog.ASSIGNED, row.getFromStatus());
        assertEquals(TaskStatusCatalog.OVERDUE, row.getToStatus());
        assertEquals(TaskStatusHistory.SwitchCode.C1, row.getSwitchCode());
        awaitUntil("manager được báo E1", () -> statusChangedFor(manager).size() == 1);
        Notification notice = statusChangedFor(manager).get(0);
        // 11-3 (English, owner 2026-10-04): with §9.2's pay consequence.
        assertTrue(notice.getBody().contains(" without pressing Start. The task moved to Overdue"), notice.getBody());
        assertTrue(notice.getBody().contains("not counted in the editor's pending pay"), notice.getBody());
        assertEquals(task.getId(), notice.getTaskId());
        assertNotNull(notice.getEmailSentAt());
    }

    /** AC4 / E1b: already Quá hạn — it stays, the manager is told, and a replay tells nobody again. */
    @Test
    void ac4_aCutReadyWhileOverdueKeepsTheTaskOverdueAndTellsTheManagerOnce() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.OVERDUE, null);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "late.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);

        assertEquals(TaskStatusCatalog.OVERDUE, reload(task).getStatus());
        TaskStatusHistory row = lastHistory(task);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, row.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.ALREADY_IN_STATE, row.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C1, row.getSwitchCode());
        awaitUntil("manager được báo E1b", () -> statusChangedFor(manager).size() == 1);
        assertTrue(statusChangedFor(manager).get(0).getBody().contains(" while the task is Overdue"));
        assertNotNull(statusChangedFor(manager).get(0).getEmailSentAt(), "11-3: App + email");

        // R8: the same READY processed again (a re-run listener) — no second row, no second notice.
        String assetId = versionRepository.findById(versionId).orElseThrow().getAssetId();
        taskSyncService.syncTaskOnVersionReady(workspace.getId(), assetId, versionId, editor.getId());
        assertEquals(1, taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size());
        assertEquals(1, statusChangedFor(manager).size());
    }

    /** §7.4 C1 off: the status stays (skip SWITCH_OFF), the uploader is still told, the manager is not. */
    @Test
    void c1Off_aReadyCutLeavesTheStatusButStillTellsTheUploader() throws Exception {
        Workspace workspace = newWorkspace();
        saveSettings(workspace, false, false);
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "manual.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        TaskStatusHistory row = lastHistory(task);
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, row.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C1, row.getSwitchCode());
        awaitUntil("người up vẫn được báo", () -> readyNoticesFor(editor).size() == 1);
        assertTrue(statusChangedFor(manager).isEmpty());
    }

    /**
     * Owner decision 2026-10-04 (V70): a workspace that never saved its settings runs with EVERY switch off. A ready cut
     * moves nothing (one SWITCH_OFF row naming C1, the uploader still hears "v1 ready", the manager nothing) — but V7 has
     * no switch: a new cut while the client holds the link still revokes it and pulls the task back to A2 (ALWAYS_ON).
     */
    @Test
    void v70_withNoSettingsRowAReadyCutMovesNothingButV7StillRevokesTheClientLink() throws Exception {
        Workspace workspace = newWorkspaceOnTheDefaults();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "defaults.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus(), "C1 is off: the status stays");
        TaskStatusHistory skip = lastHistory(task);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, skip.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, skip.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C1, skip.getSwitchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A2, skip.getToStatus());
        awaitUntil("the uploader is still told", () -> readyNoticesFor(editor).size() == 1);
        assertTrue(statusChangedFor(manager).isEmpty());

        // The manager moves it on and sends it by hand; then the editor uploads a new cut while the client holds the link.
        jdbcTemplate.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.REVIEW_A2, task.getId());
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        approveSend(manager, assetId);
        ShareLink liveLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();

        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "defaults.mp4");
        sendReady(v2);
        awaitReadyEventHandled(v2);

        Task after = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, after.getStatus(), "V7 (always on) pulls the task back");
        assertNull(after.getClientReview());
        assertNotNull(shareLinkRepository.findById(liveLink.getId()).orElseThrow().getRevokedAt());
        assertEquals(TaskStatusHistory.SwitchCode.ALWAYS_ON, lastHistory(task).getSwitchCode());
        awaitUntil("the manager is told about the revoke", () -> statusChangedFor(manager).stream()
                .anyMatch(n -> "Client link revoked: a new version is up".equals(n.getTitle())));
        // 11-12 (W5-A): App + email, the task to open, never switchable (a locked matrix row) — even with every switch off.
        Notification revoked = statusChangedFor(manager).stream()
                .filter(n -> "Client link revoked: a new version is up".equals(n.getTitle())).findFirst().orElseThrow();
        assertEquals(task.getId(), revoked.getTaskId());
        assertNotNull(revoked.getEmailSentAt(), "11-12: App + email");
        assertTrue(revoked.getBody().startsWith("Version 2 of "), revoked.getBody());
        assertTrue(workspaceSettingsRepository.findById(workspace.getId()).isEmpty(), "still on the defaults");
    }

    // ================================================================================ V7 + B7 đầu-cuối

    /**
     * AC13 end to end: upload → READY ⇒ A2 by itself (C1) ⇒ approve-send (A5) ⇒ the editor uploads a new cut while the
     * client holds the link ⇒ link revoked, task back to A2, manager told — one notice saying both.
     */
    @Test
    void ac13_aNewCutWhileTheClientHoldsTheLinkRevokesItAndPullsTheTaskBackToInternalReview() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "delivery.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();

        // F04 D2 ở đường nhân viên: đặt một deadline rồi duyệt gửi khách — A5 giữ nó.
        LocalDateTime deadline = LocalDateTime.now().plusDays(1).withNano(0);
        Task withDeadline = reload(task);
        withDeadline.setDeadline(deadline);
        taskRepository.save(withDeadline);

        approveSend(manager, assetId);
        Task sent = reload(task);
        assertEquals(deadline, sent.getDeadline());
        assertEquals("AWAITING", sent.getClientReview());
        ShareLink liveLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();

        // Editor up bản sửa trùng tên ⇒ version 2 của CÙNG asset (khuôn resolveAssetTarget).
        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "delivery.mp4");
        assertEquals(assetId, versionRepository.findById(v2).orElseThrow().getAssetId());
        sendReady(v2);

        awaitUntil("task bị kéo về A2", () -> TaskStatusCatalog.REVIEW_A2.equals(reload(task).getStatus()));
        Task pulledBack = reload(task);
        assertNull(pulledBack.getClientReview());
        assertNull(pulledBack.getClientReviewedAt());
        assertEquals(deadline, pulledBack.getDeadline(), "R3': kéo về A2 không xoá deadline");
        assertNotNull(shareLinkRepository.findById(liveLink.getId()).orElseThrow().getRevokedAt(),
                "bản chưa duyệt lại không được còn lộ qua link /r/ cũ");

        TaskStatusHistory last = lastHistory(task);
        assertEquals(TaskStatusCatalog.REVIEW_A5, last.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A2, last.getToStatus());
        assertEquals(TaskStatusHistory.Source.SYSTEM, last.getSource());
        // Spec v2 §14: the always-on V7 pull-back names the new version that caused it.
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, last.getTrigger());
        assertEquals(TaskStatusHistory.SwitchCode.ALWAYS_ON, last.getSwitchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, last.getActorType());
        assertEquals(assetId, last.getAssetId());
        assertEquals(v2, last.getVersionId());
        assertEquals(2, last.getVersionNumber());
        // C1's move for v1, the manager's approve-send, V7's pull-back for v2.
        List<TaskStatusHistory> all = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(3, all.size());
        assertEquals(TaskStatusHistory.SwitchCode.C1, all.get(0).getSwitchCode());
        assertEquals(TaskStatusHistory.Trigger.GUIDED_BUTTON, all.get(1).getTrigger());

        // Once for v1's move to A2, once when v2 pulled the task back from the client.
        awaitUntil("manager được báo hai lần", () -> statusChangedFor(manager).size() == 2);
        List<Notification> toManager = statusChangedFor(manager);
        assertEquals(1, toManager.stream().filter(n -> ("Task moved to Submitted for review").equals(n.getTitle())).count());
        assertEquals(1, toManager.stream().filter(n -> "Client link revoked: a new version is up".equals(n.getTitle())).count(),
                () -> toManager.stream().map(Notification::getTitle).toList().toString());

        // Và luồng đi tiếp được: admin duyệt lại bản mới.
        approveSend(manager, assetId);
    }

    /**
     * Decision 2026-10-03 + AC13: an A5 the client already APPROVED is still revoked when a new cut lands — the approved
     * link would otherwise show the new, unapproved head — and V7 runs with C1 off.
     */
    @Test
    void ac13_aNewCutAfterTheClientApprovedStillRevokesTheLinkEvenWithC1Off() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.REVIEW_A2, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "approved.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        approveSend(manager, assetId);
        ShareLink liveLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'APPROVED' WHERE id = ?", task.getId());
        saveSettings(workspace, false, false);

        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "approved.mp4");
        sendReady(v2);
        awaitReadyEventHandled(v2);

        Task after = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, after.getStatus());
        assertNull(after.getClientReview(), "the client mark is cleared with the link");
        assertNotNull(shareLinkRepository.findById(liveLink.getId()).orElseThrow().getRevokedAt());
        assertEquals(TaskStatusHistory.SwitchCode.ALWAYS_ON, lastHistory(task).getSwitchCode());
        awaitUntil("manager được báo thu hồi", () -> statusChangedFor(manager).stream()
                .anyMatch(n -> "Client link revoked: a new version is up".equals(n.getTitle())));
    }

    /**
     * VQ-12 (QA R1, 2026-10-03): V7 is decided by the task being with the client, not by its client mark. An A5 that
     * carries no "sent" mark ({@code clientReview} null — moved into the client group by hand while its link lives) still
     * loses the link when a new cut lands, with every switch off, and the old link no longer serves anything — the QA run
     * got 200 with the new, unapproved head in it.
     */
    @Test
    void vq12_aNewCutOnAnA5WithNoClientMarkRevokesTheLinkAndTheOldLinkServesNothing() throws Exception {
        assertANewCutTakesTheOldClientLinkAway(null);
    }

    /** VQ-12: the same after the client approved (APPROVED counts as "sent", decision 2026-10-03), switches all off. */
    @Test
    void vq12_aNewCutAfterTheClientApprovedLeavesTheOldLinkServingNothing() throws Exception {
        assertANewCutTakesTheOldClientLinkAway("APPROVED");
    }

    private void assertANewCutTakesTheOldClientLinkAway(String clientReview) throws Exception {
        Workspace workspace = newWorkspaceOnTheDefaults(); // V70: every switch off — V7 has none
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.REVIEW_A2, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "vq12.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        approveSend(manager, assetId);
        ShareLink oldLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();
        assertTrue(guestContent(oldLink).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()
                .contains(v1), "the client link serves the approved cut before the new one lands");
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = ? WHERE id = ?", clientReview, task.getId());

        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "vq12.mp4");
        assertEquals(assetId, versionRepository.findById(v2).orElseThrow().getAssetId());
        sendReady(v2);
        awaitReadyEventHandled(v2);

        assertEquals(v2, assetRepository.findById(assetId).orElseThrow().getCurrentVersionId(), "v2 is the head");
        assertNotNull(shareLinkRepository.findById(oldLink.getId()).orElseThrow().getRevokedAt(),
                "a new cut nobody re-approved revokes the link the client holds");
        String body = guestContent(oldLink)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1159))
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertFalse(body.contains(v2), "the old link never shows the new head");
        Task after = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, after.getStatus(), "V7 (always on) pulls the task back");
        assertNull(after.getClientReview());
        assertEquals(TaskStatusHistory.SwitchCode.ALWAYS_ON, lastHistory(task).getSwitchCode());
        assertTrue(workspaceSettingsRepository.findById(workspace.getId()).isEmpty(), "still on the all-off defaults");
    }

    /** The guest's {@code /r/} content read, as the client's browser makes it. */
    private org.springframework.test.web.servlet.ResultActions guestContent(ShareLink link) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v1/review/share/" + link.getSlug() + "/content")
                .header("X-Forwarded-For", "198.51.100." + (1 + new java.util.Random().nextInt(250))));
    }

    /**
     * AC37 (client-round part) + decision 2026-10-03: T3 on, the task at A6, its editor uploads the fix — the link is
     * revoked (R5) and the task goes on to A7 as "Confirm fix done" would (open notes resolved), not back to A2.
     */
    @Test
    void ac37_aRevisedCutInTheClientRoundWithT3GoesToA7AndRevokesTheLink() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.REVIEW_A2, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "round.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        approveSend(manager, assetId);
        ShareLink liveLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();
        // The client asked for changes (A6) and left a note on v1.
        jdbcTemplate.update("UPDATE \"Task\" SET status = ?, \"clientReview\" = 'CHANGES' WHERE id = ?",
                TaskStatusCatalog.REVIEW_A6, task.getId());
        String noteId = commentRepository.save(ReviewComment.builder()
                .versionId(v1).body("logo nhỏ quá").authorId(manager.getId()).internal(false).build()).getId();
        saveSettings(workspace, true, true);

        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "round.mp4");
        sendReady(v2);
        awaitReadyEventHandled(v2);

        assertEquals(TaskStatusCatalog.REVIEW_A7, reload(task).getStatus());
        assertNull(reload(task).getClientReview());
        assertNotNull(shareLinkRepository.findById(liveLink.getId()).orElseThrow().getRevokedAt());
        List<TaskStatusHistory> rows = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).stream()
                .filter(h -> v2.equals(h.getVersionId())).toList();
        assertEquals(1, rows.stream().filter(h -> h.getOutcome() == TaskStatusHistory.Outcome.CHANGED
                && h.getSwitchCode() == TaskStatusHistory.SwitchCode.T3
                && TaskStatusCatalog.REVIEW_A7.equals(h.getToStatus())).count(), rows::toString);
        assertEquals(1, rows.stream().filter(h -> h.getSwitchCode() == TaskStatusHistory.SwitchCode.ALWAYS_ON).count());
        awaitUntil("ghi chú mở đã được đóng", () -> commentRepository.findById(noteId)
                .map(c -> c.getResolvedAt() != null).orElse(false));
        // One notice for the manager: the revoke one, which says where the task went.
        awaitUntil("manager được báo", () -> statusChangedFor(manager).stream()
                .anyMatch(n -> "Client link revoked: a new version is up".equals(n.getTitle())));
        assertTrue(statusChangedFor(manager).stream()
                .noneMatch(n -> "Client feedback fixed".equals(n.getTitle())));
    }

    // ================================================================================ RV H2 · Q-RV-20: ảnh cũng bridge

    /**
     * {@code Q-RV-20} (chủ dự án chốt 2026-09-11): ảnh mới trong lúc khách cầm link đi đúng đường video — link cũ bị thu
     * hồi, task về A2 để nội bộ duyệt, manager được báo, approve-send gửi link MỚI.
     */
    @Test
    void aNewImageWhileTheClientHoldsTheLinkRevokesItAndPullsTheTaskBackToInternalReview() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User designer = newUser("designer");
        addMember(workspace, designer, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, designer, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskImageUntilReady(designer, workspace, task, "poster.png");
        awaitReadyEventHandled(v1);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus(), "C1: a ready image moves the task too");
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();

        approveSend(manager, assetId);
        ShareLink oldLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();

        String v2 = uploadTaskImageUntilReady(designer, workspace, task, "poster.png");
        assertEquals(assetId, versionRepository.findById(v2).orElseThrow().getAssetId());

        awaitUntil("task bị kéo về A2", () -> TaskStatusCatalog.REVIEW_A2.equals(reload(task).getStatus()));
        assertNull(reload(task).getClientReview());
        assertNotNull(shareLinkRepository.findById(oldLink.getId()).orElseThrow().getRevokedAt(),
                "ảnh chưa duyệt không được lộ qua link /r/ cũ");
        awaitUntil("manager được báo hai lần", () -> statusChangedFor(manager).size() == 2);
        assertEquals(1, statusChangedFor(manager).stream()
                .filter(n -> "Client link revoked: a new version is up".equals(n.getTitle())).count(),
                () -> statusChangedFor(manager).stream().map(Notification::getTitle).toList().toString());

        approveSend(manager, assetId);
        ShareLink newLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();
        assertNotEquals(oldLink.getId(), newLink.getId(), "khách nhận link mới cho bản đã duyệt lại");
    }

    // ================================================================================ không được lật

    @Test
    void aLateReadyWebhookDoesNotDragATaskThatIsAlreadyFixingFeedback() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.REVIEW_A3, null);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "late.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);

        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(task).getStatus());
        // Spec v2 §14 / AC53 / AC7: nothing moved, and the history says why — T3 (submit revised versions) is off. This
        // is the 23/07 "uploaded v2, status still fixing" case that used to leave no trace.
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        TaskStatusHistory skip = history.get(0);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, skip.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, skip.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.T3, skip.getSwitchCode());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, skip.getTrigger());
        assertEquals(TaskStatusCatalog.REVIEW_A3, skip.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A4, skip.getToStatus());
        assertEquals(versionId, skip.getVersionId());
        assertEquals(editor.getId(), skip.getChangedByUserId());
        assertTrue(statusChangedFor(manager).isEmpty());
    }

    /**
     * OC C4 (N38) / R2: webhook READY của bản CŨ tới sau bản mới không được kéo head lùi, không xoá phê duyệt, không phát
     * bridge — task/link khách và manager chỉ đi theo bản mới nhất.
     */
    @Test
    void aLateReadyForAnOlderCutDoesNotDragTheHeadBackOrBridgeAgain() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String older = uploadTaskVideoUntilProcessing(editor, workspace, task, "cut.mp4");
        String newer = uploadTaskVideoUntilProcessing(editor, workspace, task, "cut.mp4");
        String assetId = versionRepository.findById(older).orElseThrow().getAssetId();
        assertEquals(assetId, versionRepository.findById(newer).orElseThrow().getAssetId());

        sendReady(newer);
        awaitReadyEventHandled(newer);
        assertEquals(newer, assetRepository.findCurrentVersionId(assetId));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        awaitUntil("manager được báo một lần", () -> statusChangedFor(manager).size() == 1);

        String lateEventId = sendReady(older);
        awaitUntil("webhook READY trễ đã xử lý", () -> webhookEventRepository.findById(lateEventId)
                .map(e -> e.getProcessedAt() != null).orElse(false));

        assertEquals(ReviewPipelineStatus.READY, versionRepository.findById(older).orElseThrow().getPipelineStatus());
        assertEquals(newer, assetRepository.findCurrentVersionId(assetId), "head không được lùi về bản cũ");
        assertEquals(0, readyPublicationsFor(older, false), "bản cũ READY trễ không phải nội dung mới ⇒ không bridge");
        assertEquals(1, taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size());
        assertEquals(1, statusChangedFor(manager).size(), "READY trễ của bản cũ không báo manager lần hai");
    }

    /** Initiate ảnh (task-upload) + PUT R2 giả, CHƯA complete. Trả {@code data} của initiate. */
    private JsonNode initiateTaskImage(User editor, Workspace workspace, Task task, String fileName) throws Exception {
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(), "taskId", task.getId(), "fileName", fileName,
                                "mimeType", "image/png", "sizeBytes", (long) pngBytes().length))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        ReviewVersion version = versionRepository.findById(data.path("versionId").asString()).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), pngBytes(), "image/png");
        return data;
    }

    private void completeImage(User editor, JsonNode data) throws Exception {
        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("READY"));
    }

    /** OC C4 (ảnh, cùng họ N38): complete bản cũ SAU bản mới không được kéo head lùi hay bridge lại. */
    @Test
    void completingAnOlderImageAfterANewerOneDoesNotDragTheHeadBackOrBridgeAgain() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        JsonNode older = initiateTaskImage(editor, workspace, task, "frame.png");
        JsonNode newer = initiateTaskImage(editor, workspace, task, "frame.png");
        String olderId = older.path("versionId").asString();
        String newerId = newer.path("versionId").asString();
        String assetId = older.path("assetId").asString();
        assertEquals(assetId, newer.path("assetId").asString());

        completeImage(editor, newer);
        awaitReadyEventHandled(newerId);
        completeImage(editor, older);

        assertEquals(newerId, assetRepository.findCurrentVersionId(assetId), "head không được lùi về bản cũ");
        assertEquals(0, readyPublicationsFor(olderId, false), "ảnh cũ complete sau không phải nội dung mới ⇒ không bridge");
    }

    /**
     * OC C7 (N34(3) · Q-OC-11 = (a)): review-asset vẫn trả bản TẠO GẦN NHẤT (FE dựa vào nó để hiện Uploading/Processing/Failed),
     * nhưng nói thêm head đang là bản nào — để trang review vẫn phát/comment được bản đang hiện cho khách trong lúc bản mới chạy.
     */
    @Test
    void theTaskReviewAssetNamesTheHeadWhileANewerCutIsStillProcessing() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String first = uploadTaskVideoUntilProcessing(editor, workspace, task, "head.mp4");
        sendReady(first);
        awaitReadyEventHandled(first);
        String second = uploadTaskVideoUntilProcessing(editor, workspace, task, "head.mp4");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/tasks/" + task.getId() + "/review-asset")
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionId").value(second))
                .andExpect(jsonPath("$.data.pipelineStatus").value("PROCESSING"))
                .andExpect(jsonPath("$.data.headVersionId").value(first))
                .andExpect(jsonPath("$.data.headVersionNumber").value(1));
    }

    /** R1: a ready cut never reopens a Hoàn tất task — the skip is recorded, nobody is told. */
    @Test
    void aReadyVideoNeverReopensACompletedTask() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.COMPLETED, null);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "after-done.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);

        assertEquals(TaskStatusCatalog.COMPLETED, reload(task).getStatus());
        assertEquals(TaskStatusHistory.SkipReason.TASK_CLOSED, lastHistory(task).getSkipReason());
        assertTrue(statusChangedFor(manager).isEmpty());
    }

    /** AC2: Mux re-sends "ready" under a NEW event id — nothing changes and nobody is told twice. */
    @Test
    void ac2_aRedeliveredReadyWebhookDoesNotTellTheManagerTwice() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "twice.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);
        awaitUntil("manager được báo", () -> statusChangedFor(manager).size() == 1);
        int historyBefore = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size();

        // Mux gửi lại "ready" dưới một event id MỚI (đường mà ledger ON CONFLICT không chặn được).
        String secondEventId = sendReady(versionId);
        awaitUntil("webhook thứ hai đã xử lý", () -> webhookEventRepository.findById(secondEventId)
                .map(e -> e.getProcessedAt() != null).orElse(false));

        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        assertEquals(historyBefore, taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size());
        assertEquals(1, readyPublicationsFor(versionId, false),
                "casMuxReady thua ⇒ không phát ReviewVersionReadyEvent lần hai");
        assertEquals(1, statusChangedFor(manager).size());
        assertEquals(1, readyNoticesFor(editor).size(), "the uploader is not told twice either");
    }

    /**
     * AC18 (spec v2 §9.1 step 3 — replaces "still tells the uploader"): the asset was binned while Mux processed. Only the
     * technical metadata is stored: no task change, no notice to anyone, no revoke — and one history row says why.
     */
    @Test
    void ac18_aVersionThatBecomesReadyWhileItsAssetIsInTheTrashChangesNothingAndTellsNobody() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "thrown-away.mp4");
        ReviewAsset asset = assetRepository.findById(versionRepository.findById(versionId).orElseThrow().getAssetId())
                .orElseThrow();
        asset.setDeletedAt(LocalDateTime.now());
        assetRepository.save(asset);

        String eventId = sendReady(versionId);
        awaitUntil("webhook đã xử lý", () -> webhookEventRepository.findById(eventId)
                .map(e -> e.getProcessedAt() != null).orElse(false));

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.READY, version.getPipelineStatus(), "metadata vẫn được ghi");
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        assertEquals(0, readyPublicationsFor(versionId, false));
        assertNull(assetRepository.findById(asset.getId()).orElseThrow().getCurrentVersionId(),
                "D-RV-4 / RV-31: không trỏ head vào bản trong thùng rác");
        TaskStatusHistory row = lastHistory(task);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, row.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.VERSION_TRASHED, row.getSkipReason());
        assertEquals(versionId, row.getVersionId());
        // Nobody is told — not the manager, not even the uploader (spec v2 AC18).
        Thread.sleep(300);
        assertTrue(statusChangedFor(manager).isEmpty());
        assertTrue(readyNoticesFor(editor).isEmpty());
    }

    /**
     * AC18 / §14 for an image (W1 fix): an image whose asset was binned before it completed is READY with no task change,
     * no notice — and, like the video path, one VERSION_TRASHED row says why (it used to leave no trace at all).
     */
    @Test
    void ac18_anImageCompletedWhileItsAssetIsInTheTrashLeavesItsVersionTrashedRow() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User designer = newUser("designer");
        addMember(workspace, designer, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, designer, manager, TaskStatusCatalog.IN_PROGRESS, null);

        JsonNode data = initiateTaskImage(designer, workspace, task, "binned.png");
        String versionId = data.path("versionId").asString();
        ReviewAsset asset = assetRepository.findById(data.path("assetId").asString()).orElseThrow();
        asset.setDeletedAt(LocalDateTime.now());
        assetRepository.save(asset);

        completeImage(designer, data);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        assertEquals(0, readyPublicationsFor(versionId, false));
        TaskStatusHistory row = lastHistory(task);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, row.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.VERSION_TRASHED, row.getSkipReason());
        assertEquals(versionId, row.getVersionId());
    }

    /**
     * {@code RV-31} (N34 mục 4) — đường thật duy nhất để version đang nén vào thùng rác là xoá cả asset. Mux READY tới trong
     * lúc đó ⇒ ghi metadata nhưng head KHÔNG đổi, task và link khách không bị đụng. Khôi phục asset ⇒ bản mới lên head theo
     * luật chung và chạy bridge như READY thường: link khách đang cầm bị thu hồi, task về A2, manager được báo.
     */
    @Test
    void aCutThatBecomesReadyWhileItsAssetIsInTheTrashTakesTheHeadOnlyOnRestoreAndThenRunsTheBridge() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "binned.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        approveSend(manager, assetId);
        ShareLink liveLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();

        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "binned.mp4");
        assertEquals(assetId, versionRepository.findById(v2).orElseThrow().getAssetId());
        trashAction(manager, workspace, "/api/v1/review/trash", assetId).andExpect(status().isOk());

        String eventId = sendReady(v2);
        awaitUntil("webhook READY của v2 đã xử lý", () -> webhookEventRepository.findById(eventId)
                .map(e -> e.getProcessedAt() != null).orElse(false));
        assertEquals(ReviewPipelineStatus.READY, versionRepository.findById(v2).orElseThrow().getPipelineStatus(),
                "metadata vẫn được ghi để khôi phục ra bản xem được");
        String headWhileTrashed = assetRepository.findById(assetId).orElseThrow().getCurrentVersionId();
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(task).getStatus(), "AC18: no task change while binned");
        assertNull(shareLinkRepository.findById(liveLink.getId()).orElseThrow().getRevokedAt(), "AC18: no revoke");

        trashAction(manager, workspace, "/api/v1/review/trash/restore", assetId).andExpect(status().isOk());

        assertEquals(1, readyPublicationsFor(v2, false),
                "khôi phục đưa bản khách chưa thấy lên head ⇒ phải bridge như READY thường");
        assertEquals(v2, assetRepository.findById(assetId).orElseThrow().getCurrentVersionId());
        awaitUntil("task bị kéo về A2", () -> TaskStatusCatalog.REVIEW_A2.equals(reload(task).getStatus()));
        assertNotNull(shareLinkRepository.findById(liveLink.getId()).orElseThrow().getRevokedAt(),
                "bản chưa duyệt không được lộ qua link /r/ cũ");
        awaitUntil("manager được báo lần hai", () -> statusChangedFor(manager).size() == 2);
        assertEquals(v1, headWhileTrashed, "D-RV-4: READY trong thùng rác không trỏ head");
    }

    // ================================================================================ W1 fix — V7 on the whole client link

    /**
     * AC13 / §9.1 step 4 / R5 (W1 fix): a NEW output (not on the client link) becoming ready while the task is with the
     * client still kills the task's client link — the client keeps no Approve / Request changes buttons on a task that is
     * back in internal review. The revoke happens in the READY transaction itself (the event carries its count), and the
     * old slug no longer takes decisions.
     */
    @Test
    void ac13_aNewOutputOffTheClientLinkStillRevokesTheTasksClientLink() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String va = uploadTaskVideoUntilProcessing(editor, workspace, task, "a.mp4");
        sendReady(va);
        awaitReadyEventHandled(va);
        String assetA = versionRepository.findById(va).orElseThrow().getAssetId();
        approveSend(manager, assetA);
        ShareLink link = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();

        String vb = uploadTaskVideoUntilProcessing(editor, workspace, task, "b.mp4");
        assertNotEquals(assetA, versionRepository.findById(vb).orElseThrow().getAssetId(), "a second output");
        sendReady(vb);
        awaitReadyEventHandled(vb);

        Task after = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, after.getStatus());
        assertNull(after.getClientReview());
        assertNotNull(shareLinkRepository.findById(link.getId()).orElseThrow().getRevokedAt(),
                "the task's client link dies even though it never held output B");
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM event_publication WHERE event_type LIKE ? AND serialized_event LIKE ? "
                        + "AND serialized_event LIKE ?",
                Integer.class, "%ReviewVersionReadyEvent", "%" + vb + "%", "%\"linksRevoked\":1%"),
                "the link was revoked in the READY transaction, before the listener ran");
        awaitUntil("manager được báo thu hồi", () -> statusChangedFor(manager).stream()
                .anyMatch(n -> "Client link revoked: a new version is up".equals(n.getTitle())));

        // The client's old slug takes no decision any more: the task stays in internal review.
        Map<String, Object> body = Map.of("versionId", va, "decision", "REQUEST_CHANGES", "note", "đổi nhạc",
                "guestName", "Khách", "guestEmail", "khach-" + UUID.randomUUID() + "@example.com");
        mockMvc.perform(post("/api/v1/review/share/" + link.getSlug() + "/decision")
                        .with(csrf())
                        .header("X-Forwarded-For", "198.51.100." + (1 + new java.util.Random().nextInt(250)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1159));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
    }

    /**
     * R5 (W1 fix): "a new cut always revokes the client link", outside the client round too — a client link copied at A2
     * dies with the next cut. The task was never sent, so C1 decides the status (A2 stays) and the manager hears about the
     * revoke. W3-A: "Copy client link" no longer mints a link for a task that was never sent (1561), so the link here is
     * one minted before W3-A (a legacy row) — the revoke must still find it.
     */
    @Test
    void r5_aClientLinkCopiedAtA2DiesWithTheNextCut() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "copy.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/share")
                        .with(csrf()).header("Authorization", bearerFor(manager)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1561));
        ShareLink copied = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(workspace.getId()).taskId(task.getId()).name("CLIENT_BOARD").createdById(manager.getId())
                .build());
        jdbcTemplate.update("INSERT INTO \"ShareLinkItem\" (id, \"shareLinkId\", \"assetId\", \"sortIndex\", \"createdAt\") "
                + "VALUES (?, ?, ?, 0, now())", UUID.randomUUID().toString(), copied.getId(), assetId);

        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "copy.mp4");
        sendReady(v2);
        awaitReadyEventHandled(v2);

        assertNotNull(shareLinkRepository.findById(copied.getId()).orElseThrow().getRevokedAt(),
                "a link that would serve v2, which nobody approved, must die");
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        assertEquals(TaskStatusHistory.SkipReason.ALREADY_IN_STATE, lastHistory(task).getSkipReason());
        awaitUntil("manager được báo thu hồi", () -> statusChangedFor(manager).stream()
                .anyMatch(n -> "Client link revoked: a new version is up".equals(n.getTitle())));
    }

    /**
     * 11-12 (W5 review fix): a STAFF share holding the cut of an internal-round task (A2, never sent) dies with the next
     * cut (R5) — but it is not the client's link, so the managers get no locked "Client link revoked" email. At A2 the
     * READY moves nothing (C1: already there), so nobody is told anything.
     */
    @Test
    void aStaffShareOnAnInternalRoundTaskDiesWithoutTheClientLinkNotice() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "staff.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        ShareLink staff = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(workspace.getId()).name("Internal check").createdById(manager.getId()).build());
        jdbcTemplate.update("INSERT INTO \"ShareLinkItem\" (id, \"shareLinkId\", \"assetId\", \"sortIndex\", \"createdAt\") "
                + "VALUES (?, ?, ?, 0, now())", UUID.randomUUID().toString(), staff.getId(), assetId);
        int noticesBefore = statusChangedFor(manager).size();

        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "staff.mp4");
        sendReady(v2);
        awaitReadyEventHandled(v2);

        assertNotNull(shareLinkRepository.findById(staff.getId()).orElseThrow().getRevokedAt(),
                "R5: a link that would serve v2, which nobody approved, dies whoever made it");
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        assertEquals(TaskStatusHistory.SkipReason.ALREADY_IN_STATE, lastHistory(task).getSkipReason());
        assertEquals(noticesBefore, statusChangedFor(manager).size(), "no notice: the client never held that link");
        assertTrue(statusChangedFor(manager).stream()
                .noneMatch(n -> "Client link revoked: a new version is up".equals(n.getTitle())));
    }

    /**
     * R5 / R6 / R11 (W1 fix): an editor who may not send only ever SEES the live client link with their cut on it — after
     * V7 killed it they cannot mint a new one with "Copy client link", cannot put an unsent cut on the live one, and cannot
     * un-revoke a link even if they created it (only admins write share links).
     */
    @Test
    void anEditorWhoMayNotSendNeverMintsExtendsOrReopensTheClientLink() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "cut.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        approveSend(manager, assetId);
        ShareLink sent = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();

        // A second output still processing: the live link does not hold it, and the editor may not add it.
        String vb = uploadTaskVideoUntilProcessing(editor, workspace, task, "other.mp4");
        String assetB = versionRepository.findById(vb).orElseThrow().getAssetId();
        mockMvc.perform(post("/api/v1/review/assets/" + assetB + "/share")
                        .with(csrf()).header("Authorization", bearerFor(editor)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1402));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM \"ShareLinkItem\" WHERE \"shareLinkId\" = ? AND \"assetId\" = ?",
                Integer.class, sent.getId(), assetB), "the unsent cut is not put on the client's link");
        // The cut that IS on it: the editor sees the very link the client holds.
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/share")
                        .with(csrf()).header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(sent.getId()));

        // V7: a new cut kills the link; nobody may mint a fresh one but a sender.
        String v2 = uploadTaskVideoUntilProcessing(editor, workspace, task, "cut.mp4");
        sendReady(v2);
        awaitReadyEventHandled(v2);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/share")
                        .with(csrf()).header("Authorization", bearerFor(editor)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1402));
        assertTrue(sharesOf(task).stream().allMatch(s -> s.getRevokedAt() != null), "no live client link was minted");

        // Even as its creator, an editor cannot bring the dead link back.
        jdbcTemplate.update("UPDATE \"ShareLink\" SET \"createdById\" = ? WHERE id = ?", editor.getId(), sent.getId());
        mockMvc.perform(post("/api/v1/review/shares/" + sent.getId() + "/revoke")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"revoked\":false}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1309));
        assertNotNull(shareLinkRepository.findById(sent.getId()).orElseThrow().getRevokedAt());
    }

    /**
     * §9.2 (W1 fix): restoring a cut is the admin's act, not the editor's submission. A cut that became ready in the
     * trash, restored after the task was handed to another editor (Nhận task), does not put the task in Quá hạn (E1) and
     * tells nobody "nộp mà chưa Bắt đầu" — the C1 part is one skip row saying why.
     */
    @Test
    void aRestoredCutNeverRunsE1AgainstAReassignedTask() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        User editor2 = newUser("editor2");
        addMember(workspace, editor2, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "old.mp4");
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        trashAction(manager, workspace, "/api/v1/review/trash", assetId).andExpect(status().isOk());
        String eventId = sendReady(v1);
        awaitUntil("webhook READY đã xử lý", () -> webhookEventRepository.findById(eventId)
                .map(e -> e.getProcessedAt() != null).orElse(false));
        jdbcTemplate.update("UPDATE \"Task\" SET \"assigneeId\" = ?, status = ? WHERE id = ?",
                editor2.getId(), TaskStatusCatalog.ASSIGNED, task.getId());

        trashAction(manager, workspace, "/api/v1/review/trash/restore", assetId).andExpect(status().isOk());
        awaitReadyEventHandled(v1);

        assertEquals(TaskStatusCatalog.ASSIGNED, reload(task).getStatus(), "no E1 for a restore");
        TaskStatusHistory last = lastHistory(task);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, last.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.OTHER, last.getSkipReason());
        assertEquals("headChangedByRestoreOrStack", last.getReason());
        assertEquals(TaskStatusHistory.SwitchCode.C1, last.getSwitchCode());
        assertTrue(statusChangedFor(manager).isEmpty(), () -> statusChangedFor(manager).stream()
                .map(Notification::getTitle).toList().toString());
    }

    // ================================================================================ fixtures

    private void approveSend(User manager, String assetId) throws Exception {
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
    }

    /** C1 and T3 for one workspace (the rest as {@link #newWorkspace} left them). */
    private void saveSettings(Workspace workspace, boolean moveToReviewWhenReady, boolean autoSubmitRevisedVersions) {
        WorkspaceSettings settings = workspaceSettingsRepository.findById(workspace.getId())
                .orElse(WorkspaceSettings.defaults(workspace.getId()));
        settings.setMoveToReviewWhenReady(moveToReviewWhenReady);
        settings.setAutoSubmitRevisedVersions(autoSubmitRevisedVersions);
        workspaceSettingsRepository.save(settings);
    }

    /** The uploader's "vN ready" notices. */
    private List<Notification> readyNoticesFor(User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == NotificationType.VIDEO_VERSION_UPLOADED)
                .collect(Collectors.toList());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    /**
     * A workspace with C1-C3 on: the §9.1 table these tests cover runs under C1, which is off by default since V70 (owner
     * decision 2026-10-04). Tests of C1 off turn it off again with {@link #saveSettings}.
     */
    private Workspace newWorkspace() {
        Workspace workspace = newWorkspaceOnTheDefaults();
        AutomationSwitchesFixture.coreOn(workspaceSettingsRepository, workspace.getId());
        return workspace;
    }

    /** A workspace that never saved its settings: every switch off (V70). */
    private Workspace newWorkspaceOnTheDefaults() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    private void addMember(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }

    private Task newTask(Workspace workspace, User assignee, User assignedBy, String status, LocalDateTime deadline) {
        return taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID())
                .status(status)
                .workspaceId(workspace.getId())
                .assigneeId(assignee.getId())
                .assignedById(assignedBy == null ? null : assignedBy.getId())
                .deadline(deadline)
                .value(BigDecimal.ZERO)
                .build());
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private TaskStatusHistory lastHistory(Task task) {
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertTrue(!history.isEmpty(), "chưa có dòng lịch sử nào");
        return history.get(history.size() - 1);
    }

    private List<Notification> statusChangedFor(User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == NotificationType.TASK_STATUS_CHANGED)
                .collect(Collectors.toList());
    }

    private List<ShareLink> sharesOf(Task task) {
        return shareLinkRepository.findAll().stream()
                .filter(s -> task.getId().equals(s.getTaskId()))
                .collect(Collectors.toList());
    }

    /** Đưa một video đi hết initiate (task-upload) → PUT R2 → complete → PROCESSING + có muxAssetId. */
    private String uploadTaskVideoUntilProcessing(User editor, Workspace workspace, Task task, String fileName)
            throws Exception {
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "taskId", task.getId(),
                                "fileName", fileName,
                                "mimeType", "video/mp4",
                                // AF A1.1: complete so kích thước thật với số khai — khai đúng số byte sẽ PUT lên R2 giả.
                                "sizeBytes", (long) mp4Bytes().length))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), mp4Bytes(), "video/mp4");

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("PROCESSING"));

        awaitUntil("versionId=" + versionId + " được gắn muxAssetId",
                () -> versionRepository.findById(versionId).map(v -> v.getMuxAssetId() != null).orElse(false));
        return versionId;
    }

    /** RV H2 — ảnh đi initiate (task-upload) → PUT R2 → complete ⇒ READY ngay, không qua Mux. */
    private String uploadTaskImageUntilReady(User editor, Workspace workspace, Task task, String fileName) throws Exception {
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "taskId", task.getId(),
                                "fileName", fileName,
                                "mimeType", "image/png",
                                // AF A1.1: complete so kích thước thật với số khai — khai đúng số byte sẽ PUT lên R2 giả.
                                "sizeBytes", (long) pngBytes().length))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), pngBytes(), "image/png");

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("READY"));
        return versionId;
    }

    private static byte[] pngBytes() {
        byte[] head = new byte[64];
        head[0] = (byte) 0x89;
        head[1] = 0x50;
        head[2] = 0x4E;
        head[3] = 0x47;
        return head;
    }

    /** Ký bằng verifier thật rồi POST vào endpoint thật. Trả event id của webhook. */
    private String sendReady(String versionId) throws Exception {
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        String eventId = "evt_" + UUID.randomUUID();
        String body = objectMapper.writeValueAsString(fakeMuxService.readyWebhookPayload(eventId, muxAssetId));
        mockMvc.perform(post("/api/v1/webhooks/mux")
                        .header("Mux-Signature", signatureVerifier.sign(body, Instant.now().getEpochSecond()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
        return eventId;
    }

    /** Bỏ vào / khôi phục từ thùng rác đúng một ASSET qua endpoint thật. */
    private org.springframework.test.web.servlet.ResultActions trashAction(User user, Workspace workspace, String path,
                                                                           String assetId) throws Exception {
        return mockMvc.perform(post(path)
                .with(csrf())
                .header("Authorization", bearerFor(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "workspaceId", workspace.getId(),
                        "items", List.of(Map.of("type", "ASSET", "id", assetId))))));
    }

    private int readyPublicationsFor(String versionId, boolean completedOnly) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM event_publication WHERE event_type LIKE ? AND serialized_event LIKE ?"
                        + (completedOnly ? " AND completion_date IS NOT NULL" : ""),
                Integer.class, "%ReviewVersionReadyEvent", "%" + versionId + "%");
        return count == null ? 0 : count;
    }

    /** Listener của ReviewVersionReadyEvent cho version này ĐÃ chạy xong (kể cả khi nó quyết định không làm gì). */
    private void awaitReadyEventHandled(String versionId) {
        awaitUntil("ReviewVersionReadyEvent của " + versionId + " hoàn tất",
                () -> readyPublicationsFor(versionId, true) >= 1);
    }

    private void awaitUntil(String what, java.util.function.BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Quá 15s mà vẫn chưa xảy ra: " + what);
    }

    private static byte[] mp4Bytes() {
        byte[] head = new byte[64];
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, head, 4, 4);
        System.arraycopy("isom".getBytes(StandardCharsets.US_ASCII), 0, head, 8, 4);
        return head;
    }

    @SuppressWarnings("unused")
    private static Set<String> ids(List<Notification> notifications) {
        return notifications.stream().map(Notification::getId).collect(Collectors.toSet());
    }
}
