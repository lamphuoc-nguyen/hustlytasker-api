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
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.media.MuxSignatureVerifier;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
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
 * RV Giai đoạn B — {@code RV-1}: version VIDEO READY lật Task sang A2, thu hồi link khách, báo manager.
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

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
        fakeMuxService.reset();
    }

    // ================================================================================ F7: IN_PROGRESS → A2

    /** VX-E08 (replaces RV-1's automatic move): a finished upload is a file state; the editor submits the version. */
    @Test
    void aReadyVideoLeavesTheTaskInProgressUntilTheEditorSubmitsIt() throws Exception {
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

        // The version is there, the task is still being worked on — nothing moved, nobody told yet.
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        assertTrue(taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).isEmpty());
        assertTrue(statusChangedFor(manager).isEmpty());

        submitForReview(editor, task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        // F04 D2: chỉ Revision/Hoàn tất xoá deadline — A2 giữ nguyên.
        assertEquals(deadline, reload(task).getDeadline());

        // The manager who assigned it hears about the submission, with the editor as actor.
        List<Notification> toManager = statusChangedFor(manager);
        assertEquals(1, toManager.size());
        Notification notification = toManager.get(0);
        assertEquals("Editor đã gửi bản để duyệt", notification.getTitle());
        assertEquals(task.getId(), notification.getTaskId());
        assertEquals(editor.getId(), notification.getActorId());
        assertTrue(statusChangedFor(editor).isEmpty());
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
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        submitForReview(editorAdmin, task);
        // TaskAdminNotifier ghi SAU khi transaction của listener commit — chờ nó, đừng đọc ngay.
        awaitUntil("owner được báo", () -> statusChangedFor(owner).size() == 1);
        assertEquals(1, statusChangedFor(otherAdmin).size());
        assertTrue(statusChangedFor(member).isEmpty(), "MEMBER không phải manager");
        assertTrue(statusChangedFor(editorAdmin).isEmpty(), "người up bị loại kể cả khi là ADMIN");
    }

    // ================================================================================ revoke + B7 đầu-cuối

    /**
     * Đường đầu-cuối chứng minh {@code RV-1} đóng: upload → READY ⇒ A2 KHÔNG cần đổi status tay ⇒
     * approve-send chạy (B7); rồi editor up bản mới trong lúc khách đang cầm link ⇒ link bị thu hồi, task về
     * A2, manager được báo — kể cả khi cú lật A2 là no-op vì bước thu hồi đã tự ghi A2.
     */
    @Test
    void aNewCutWhileTheClientHoldsTheLinkRevokesItAndPullsTheTaskBackToInternalReview() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String v1 = uploadTaskVideoUntilProcessing(editor, workspace, task, "delivery.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        submitForReview(editor, task);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();

        // F04 D2 ở đường nhân viên: đặt một deadline rồi duyệt gửi khách — A5 giữ nó.
        LocalDateTime deadline = LocalDateTime.now().plusDays(1).withNano(0);
        Task withDeadline = reload(task);
        withDeadline.setDeadline(deadline);
        taskRepository.save(withDeadline);

        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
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
        assertEquals(deadline, pulledBack.getDeadline(), "F04 D2: kéo về A2 không xoá deadline");
        assertNotNull(shareLinkRepository.findById(liveLink.getId()).orElseThrow().getRevokedAt(),
                "bản chưa duyệt lại không được còn lộ qua link /r/ cũ");

        TaskStatusHistory last = lastHistory(task);
        assertEquals(TaskStatusCatalog.REVIEW_A5, last.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A2, last.getToStatus());
        assertEquals(TaskStatusHistory.Source.SYSTEM, last.getSource());

        // Once for the editor's submit, once when the new cut pulled the task back from the client.
        List<Notification> toManager = statusChangedFor(manager);
        assertEquals(2, toManager.size(), () -> toManager.stream().map(Notification::getBody).toList().toString());
        assertEquals(1, toManager.stream().filter(n -> "Editor đã gửi bản để duyệt".equals(n.getTitle())).count());
        assertEquals(1, toManager.stream().filter(n -> "Editor đã nộp video".equals(n.getTitle())).count());

        // Và luồng đi tiếp được: admin duyệt lại bản mới.
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
    }

    // ================================================================================ RV H2 · Q-RV-20: ảnh cũng bridge

    /**
     * {@code Q-RV-20} (chủ dự án chốt 2026-09-11): ảnh mới trong lúc khách cầm link đi đúng đường video — link cũ bị thu
     * hồi, task về A2 để nội bộ duyệt, manager được báo, approve-send gửi link MỚI. Trước H2 (D-RV-4) link cũ còn sống và
     * khách thấy ngay bản chưa ai duyệt.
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
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        submitForReview(designer, task);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();

        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
        ShareLink oldLink = sharesOf(task).stream().filter(s -> s.getRevokedAt() == null).findFirst().orElseThrow();

        String v2 = uploadTaskImageUntilReady(designer, workspace, task, "poster.png");
        assertEquals(assetId, versionRepository.findById(v2).orElseThrow().getAssetId());

        awaitUntil("task bị kéo về A2", () -> TaskStatusCatalog.REVIEW_A2.equals(reload(task).getStatus()));
        assertNull(reload(task).getClientReview());
        assertNotNull(shareLinkRepository.findById(oldLink.getId()).orElseThrow().getRevokedAt(),
                "ảnh chưa duyệt không được lộ qua link /r/ cũ");
        awaitUntil("manager được báo hai lần", () -> statusChangedFor(manager).size() == 2);
        assertEquals(1, statusChangedFor(manager).stream().filter(n -> "Editor đã nộp ảnh".equals(n.getTitle())).count(),
                () -> statusChangedFor(manager).stream().map(Notification::getTitle).toList().toString());

        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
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
        assertTrue(taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).isEmpty());
        assertTrue(statusChangedFor(manager).isEmpty());
    }

    /**
     * OC C4 (N38): webhook READY của bản CŨ tới sau bản mới (Mux nén bản nhỏ chậm hơn, hoặc webhook lạc rồi janitor F3 hứng)
     * không được kéo head lùi, không xoá phê duyệt, không phát bridge — link khách/task chỉ đi theo bản mới nhất.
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

        String lateEventId = sendReady(older);
        awaitUntil("webhook READY trễ đã xử lý", () -> webhookEventRepository.findById(lateEventId)
                .map(e -> e.getProcessedAt() != null).orElse(false));

        assertEquals(ReviewPipelineStatus.READY, versionRepository.findById(older).orElseThrow().getPipelineStatus());
        assertEquals(newer, assetRepository.findCurrentVersionId(assetId), "head không được lùi về bản cũ");
        assertEquals(0, readyPublicationsFor(older, false), "bản cũ READY trễ không phải nội dung mới ⇒ không bridge");
        // VX-E08: a finished upload tells nobody by itself — neither the first READY nor the late one moves the task.
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        assertTrue(statusChangedFor(manager).isEmpty(), "VX-E08: READY trễ cũng không được báo manager");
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
        assertTrue(statusChangedFor(manager).isEmpty());
    }

    @Test
    void aRedeliveredReadyWebhookDoesNotTellTheManagerTwice() throws Exception {
        Workspace workspace = newWorkspace();
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, null);

        String versionId = uploadTaskVideoUntilProcessing(editor, workspace, task, "twice.mp4");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);
        int historyBefore = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size();

        // Mux gửi lại "ready" dưới một event id MỚI (đường mà ledger ON CONFLICT không chặn được).
        String secondEventId = sendReady(versionId);
        awaitUntil("webhook thứ hai đã xử lý", () -> webhookEventRepository.findById(secondEventId)
                .map(e -> e.getProcessedAt() != null).orElse(false));

        assertTrue(statusChangedFor(manager).isEmpty(), "VX-E08: a finished upload tells nobody by itself");
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        assertEquals(historyBefore, taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size());
        assertEquals(1, readyPublicationsFor(versionId, false),
                "casMuxReady thua ⇒ không phát ReviewVersionReadyEvent lần hai");
    }

    @Test
    void aVersionThatBecomesReadyWhileItsAssetIsInTheTrashLeavesTheTaskAloneButStillTellsTheUploader() throws Exception {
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
        assertTrue(statusChangedFor(manager).isEmpty());
        assertNull(assetRepository.findById(asset.getId()).orElseThrow().getCurrentVersionId(),
                "D-RV-4 / RV-31: không trỏ head vào bản trong thùng rác");
        // Người up vẫn được báo (giữ từ trước RV).
        assertTrue(notificationRepository.findAll().stream()
                .anyMatch(n -> editor.getId().equals(n.getUserId())
                        && n.getType() == NotificationType.VIDEO_VERSION_UPLOADED));
    }

    /**
     * {@code RV-31} (N34 mục 4) — đường thật duy nhất để version đang nén vào thùng rác là xoá cả asset (xoá lẻ version đang
     * chạy là {@code 1330}). Mux READY tới trong lúc đó ⇒ ghi metadata nhưng head KHÔNG đổi (D-RV-4, khuôn
     * {@code ready_on_trashed_version} của hệ cũ). Khôi phục asset ⇒ bản mới lên head theo luật chung và chạy bridge như READY
     * thường: link khách đang cầm bị thu hồi, task về A2, manager được báo. Trước khi vá: head bị trỏ ngay lúc READY, lượt
     * khôi phục thấy head "đã đúng" nên không bridge ⇒ khách mở link cũ thấy bản chưa ai duyệt.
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
        submitForReview(editor, task);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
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

    // ================================================================================ fixtures

    /** VX-E08 — the editor's own Submit for review (the task status endpoint, as the review page calls it). */
    private void submitForReview(User editor, Task task) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/v1/tasks/" + task.getId() + "/status")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "status", TaskStatusCatalog.REVIEW_A2, "version", reload(task).getVersion()))))
                .andExpect(status().isOk());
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

    private Workspace newWorkspace() {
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
