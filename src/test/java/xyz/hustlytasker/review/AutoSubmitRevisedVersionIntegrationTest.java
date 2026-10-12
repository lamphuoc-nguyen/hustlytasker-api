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
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.media.MuxSignatureVerifier;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec v2 §7.2 T3 / V3a end to end, the user's own path: {@code task-upload/initiate} → R2 → {@code complete} (the cut is
 * PROCESSING) → a signed Mux READY webhook → the durable READY listener → the task. Switched on through the real settings
 * endpoint.
 *
 * <p>AC36 (A3 → A4 when the task's editor's fix is ready: open notes resolved, the manager told), AC38 (nothing while the
 * fix is still processing), AC39 (an uploader who is not the task's editor nor an admin submits nothing), AC37 (the client
 * round: A6 → A7 with the link revoked) and AC51 for T3 (switching it on moves no existing task) — each with the §7.2 T3
 * item 7 history text "Auto: revised version submitted (vN ready, uploaded by name)".
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AutoSubmitRevisedVersionIntegrationTest {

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

    private static final String FIX_CONFIRMED = "Internal feedback fixed"; // 11-5 (W5-A: English)

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private FakeMuxService fakeMuxService;
    @Autowired private MuxSignatureVerifier signatureVerifier;

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
        fakeMuxService.reset();
    }

    /** A task whose first cut was reviewed: v1 ready (A2), the manager closed the feedback round (A3) with an open note. */
    private record FixRound(Workspace ws, User manager, User editor, Task task, String v1, String assetId, String noteId) {
    }

    private FixRound internalFixRound() throws Exception {
        Workspace ws = newWorkspace();
        User manager = newUser("manager");
        addMember(ws, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(ws, editor, WorkspaceRole.MEMBER);
        Task task = newTask(ws, editor, manager, TaskStatusCatalog.IN_PROGRESS);
        // C1 moves the ready v1 to A2 — off by default since V70 (owner decision 2026-10-04), so switched on like T3 is.
        switchC1(ws, manager);

        String v1 = uploadTaskVideoUntilProcessing(editor, ws, task, "cut.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(task).getStatus());
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        String noteId = commentRepository.save(ReviewComment.builder().versionId(v1).body("logo too small")
                .authorId(manager.getId()).internal(true).build()).getId();
        // V2: the manager closes the feedback round — the real endpoint.
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/feedback-done").with(csrf())
                        .header("Authorization", bearerFor(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A3));
        return new FixRound(ws, manager, editor, task, v1, assetId, noteId);
    }

    private void switchC1(Workspace ws, User admin) throws Exception {
        mockMvc.perform(patch("/api/v1/workspaces/" + ws.getId() + "/settings").with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moveToReviewWhenReady\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.moveToReviewWhenReady").value(true));
    }

    private void switchT3(Workspace ws, User admin, boolean on) throws Exception {
        mockMvc.perform(patch("/api/v1/workspaces/" + ws.getId() + "/settings").with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"autoSubmitRevisedVersions\":" + on + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.autoSubmitRevisedVersions").value(on));
    }

    private List<TaskStatusHistory> t3Rows(Task task, String versionId) {
        return historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).stream()
                .filter(h -> h.getSwitchCode() == TaskStatusHistory.SwitchCode.T3)
                .filter(h -> versionId.equals(h.getVersionId()))
                .toList();
    }

    // ================================================================================ AC36 + AC38

    /**
     * AC38 then AC36: T3 on, the task at A3. While the editor's fix is still processing nothing moves (T3 never acts on
     * an upload); once it is READY the task is A4 — "Auto: revised version submitted (v2 ready, uploaded by …)" — the
     * open note on the cut is resolved and the manager is told, as "Confirm fix done" would do.
     */
    @Test
    void ac36_ac38_theEditorsFixSubmitsItselfOnlyOnceItIsReady() throws Exception {
        FixRound r = internalFixRound();
        switchT3(r.ws(), r.manager(), true);

        String v2 = uploadTaskVideoUntilProcessing(r.editor(), r.ws(), r.task(), "cut.mp4");
        assertEquals(r.assetId(), versionRepository.findById(v2).orElseThrow().getAssetId(), "a new version of the cut");
        // AC38: still processing — the task has not moved and T3 has not even looked.
        assertEquals(ReviewPipelineStatus.PROCESSING, versionRepository.findById(v2).orElseThrow().getPipelineStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(r.task()).getStatus());
        assertTrue(t3Rows(r.task(), v2).isEmpty());

        sendReady(v2);
        awaitReadyEventHandled(v2);

        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(r.task()).getStatus());
        List<TaskStatusHistory> rows = t3Rows(r.task(), v2);
        assertEquals(1, rows.size(), rows::toString);
        TaskStatusHistory row = rows.get(0);
        assertEquals(TaskStatusHistory.Outcome.CHANGED, row.getOutcome());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, row.getTrigger());
        assertEquals(TaskStatusCatalog.REVIEW_A3, row.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.getToStatus());
        assertEquals(r.editor().getId(), row.getChangedByUserId());
        assertEquals(2, row.getVersionNumber());
        assertEquals("Auto: revised version submitted (v2 ready, uploaded by " + r.editor().getUsername() + ")",
                row.getReason());

        awaitUntil("the open note on the cut is resolved", () -> commentRepository.findById(r.noteId())
                .map(c -> c.getResolvedAt() != null).orElse(false));
        awaitUntil("the manager is told", () -> noticesTitled(r.manager(), FIX_CONFIRMED).size() == 1);
        assertTrue(noticesTitled(r.editor(), FIX_CONFIRMED).isEmpty(), "never the uploader");
    }

    // ================================================================================ AC39

    /**
     * AC39 / R11: the fix becomes ready after the task moved to another editor — its uploader is no longer the task's
     * editor (nor an admin), so T3 does not submit it: the task stays A3, the note stays open, the skip says why.
     */
    @Test
    void ac39_aFixFromSomeoneWhoMayNotConfirmItIsNotSubmitted() throws Exception {
        FixRound r = internalFixRound();
        switchT3(r.ws(), r.manager(), true);
        User editor2 = newUser("editor2");
        addMember(r.ws(), editor2, WorkspaceRole.MEMBER);

        String v2 = uploadTaskVideoUntilProcessing(r.editor(), r.ws(), r.task(), "cut.mp4");
        jdbcTemplate.update("UPDATE \"Task\" SET \"assigneeId\" = ? WHERE id = ?", editor2.getId(), r.task().getId());
        sendReady(v2);
        awaitReadyEventHandled(v2);

        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(r.task()).getStatus());
        List<TaskStatusHistory> rows = t3Rows(r.task(), v2);
        assertEquals(1, rows.size(), rows::toString);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, rows.get(0).getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.NOT_PERMITTED, rows.get(0).getSkipReason());
        assertEquals("Auto: revised version not submitted (v2 ready, uploaded by " + r.editor().getUsername() + ")",
                rows.get(0).getReason());
        assertNull(commentRepository.findById(r.noteId()).orElseThrow().getResolvedAt());
        assertTrue(noticesTitled(r.manager(), FIX_CONFIRMED).isEmpty());
    }

    // ================================================================================ AC37

    /**
     * AC37 + decision 2026-10-03: T3 on, the client asked for changes (A6); the editor's fix is ready — the client link is
     * revoked (V7, always) and the task goes on to A7 as "Confirm fix done" would, with the T3 history text.
     */
    @Test
    void ac37_theEditorsFixInTheClientRoundGoesToA7() throws Exception {
        FixRound r = internalFixRound();
        // Round two: fixed, approved and sent to the client, who asked for changes.
        jdbcTemplate.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.REVIEW_A2, r.task().getId());
        mockMvc.perform(post("/api/v1/review/assets/" + r.assetId() + "/approve-send").with(csrf())
                        .header("Authorization", bearerFor(r.manager())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
        awaitUntil("the client link exists", () -> liveShares(r.task()).size() == 1);
        ShareLink link = liveShares(r.task()).get(0);
        jdbcTemplate.update("UPDATE \"Task\" SET status = ?, \"clientReview\" = 'CHANGES' WHERE id = ?",
                TaskStatusCatalog.REVIEW_A6, r.task().getId());
        switchT3(r.ws(), r.manager(), true);

        String v2 = uploadTaskVideoUntilProcessing(r.editor(), r.ws(), r.task(), "cut.mp4");
        sendReady(v2);
        awaitReadyEventHandled(v2);

        assertEquals(TaskStatusCatalog.REVIEW_A7, reload(r.task()).getStatus());
        assertNotNull(shareLinkRepository.findById(link.getId()).orElseThrow().getRevokedAt(), "R5: the link is revoked");
        TaskStatusHistory t3 = t3Rows(r.task(), v2).stream()
                .filter(h -> h.getOutcome() == TaskStatusHistory.Outcome.CHANGED).findFirst().orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A7, t3.getToStatus());
        assertEquals("Auto: revised version submitted (v2 ready, uploaded by " + r.editor().getUsername() + ")",
                t3.getReason());
    }

    // ================================================================================ AC51 (T3)

    /** AC51 / §7.1: switching T3 on is not retroactive — a task already waiting at A3 does not move by itself. */
    @Test
    void ac51_switchingT3OnMovesNoExistingTask() throws Exception {
        FixRound r = internalFixRound();
        int rowsBefore = historyRepository.findByTaskIdOrderByCreatedAtAsc(r.task().getId()).size();

        switchT3(r.ws(), r.manager(), true);

        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(r.task()).getStatus());
        assertEquals(rowsBefore, historyRepository.findByTaskIdOrderByCreatedAtAsc(r.task().getId()).size());
    }

    // ================================================================================ fixtures

    private List<ShareLink> liveShares(Task task) {
        return shareLinkRepository.findAll().stream()
                .filter(s -> task.getId().equals(s.getTaskId()) && s.getRevokedAt() == null)
                .toList();
    }

    private List<Notification> noticesTitled(User user, String title) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == NotificationType.TASK_STATUS_CHANGED && title.equals(n.getTitle()))
                .toList();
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

    private Task newTask(Workspace workspace, User assignee, User assignedBy, String status) {
        return taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID())
                .status(status)
                .workspaceId(workspace.getId())
                .assigneeId(assignee.getId())
                .assignedById(assignedBy.getId())
                .value(BigDecimal.ZERO)
                .build());
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    /** initiate (task-upload) → PUT R2 → complete → PROCESSING with a muxAssetId. */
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

        awaitUntil("versionId=" + versionId + " has a muxAssetId",
                () -> versionRepository.findById(versionId).map(v -> v.getMuxAssetId() != null).orElse(false));
        return versionId;
    }

    /** Signed with the real verifier, posted to the real endpoint. */
    private void sendReady(String versionId) throws Exception {
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        String eventId = "evt_" + UUID.randomUUID();
        String body = objectMapper.writeValueAsString(fakeMuxService.readyWebhookPayload(eventId, muxAssetId));
        mockMvc.perform(post("/api/v1/webhooks/mux")
                        .header("Mux-Signature", signatureVerifier.sign(body, Instant.now().getEpochSecond()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    /** The READY listener for this version has finished (including when it decided to do nothing). */
    private void awaitReadyEventHandled(String versionId) {
        awaitUntil("ReviewVersionReadyEvent of " + versionId + " completed", () -> {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM event_publication WHERE event_type LIKE ? AND serialized_event LIKE ?"
                            + " AND completion_date IS NOT NULL",
                    Integer.class, "%ReviewVersionReadyEvent", "%" + versionId + "%");
            return count != null && count >= 1;
        });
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
        throw new AssertionError("Not within 15s: " + what);
    }

    private static byte[] mp4Bytes() {
        byte[] head = new byte[64];
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, head, 4, 4);
        System.arraycopy("isom".getBytes(StandardCharsets.US_ASCII), 0, head, 8, 4);
        return head;
    }
}
