package xyz.hustlytasker.review;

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
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.scheduler.ClientFeedbackReopenJob;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec v2 §7.2 T2 (V5a) end to end on Postgres: the client comments through the real {@code /r/} endpoints, the job's
 * sweep fires, the client page reads {@code reopensAt}. Time is moved by back-dating rows (the comment, the T2 stamp, the last
 * send), exactly like the 30 minutes would.
 *
 * <p>Covers AC31 (one reopen 30 minutes after the LAST comment, one notice each, one history row, the page shows the
 * time), AC32 (Request changes reopens at once, no second reopen), AC33 (Approve cancels, A5 stays), AC34 (inert while C2
 * is off), AC35 (T2 off: a comment is only a comment), AC51 (switching T2 on never acts on earlier comments), AC52
 * (switching T2 off cancels a pending window, and switching it back on does not revive it), staff comments not counting,
 * a comment on an older version not counting, the task leaving A5 / the link being revoked, and the §15 race (R8).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClientFeedbackReopenIntegrationTest {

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

    private static final String BASE = "/api/v1/review/share/";
    private static final String TITLE = "The client left feedback — the task reopened for changes"; // 11-8 via T2 (W5-A: English)
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository settingsRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private TaskSyncService taskSyncService;
    @Autowired private ClientFeedbackReopenService reopenService;
    /**
     * The real minute job is replaced so its cron cannot fire between a test's steps (a race test reads the window, then
     * the client clicks, then the timer fires — exactly that order). {@link #runJob} does the job's sweep in its place;
     * the job's own wiring is pinned by ClientFeedbackReopenJobTest and ReviewAutomationIntegrationTest.
     */
    @MockitoBean private ClientFeedbackReopenJob reopenJob;

    /** One sweep of the job: every due window, each fired on its own. */
    private void runJob() {
        for (ClientFeedbackReopenService.Window window : reopenService.dueWindows(500)) {
            reopenService.reopen(window);
        }
    }

    // ================================================================================ fixtures

    /** A task sent to the client: A5, AWAITING, sent 2 hours ago, its cut (v1 READY) on its live CLIENT_BOARD link. */
    private record Scene(Workspace ws, User admin, User editor, Task task, ReviewAsset asset, String head,
                         ShareLink link) {
    }

    private Scene sentScene(boolean t2, boolean c2) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        User admin = member(ws, WorkspaceRole.ADMIN);
        User editor = member(ws, WorkspaceRole.MEMBER);
        settingsRepository.save(WorkspaceSettings.builder().workspaceId(ws.getId())
                .reopenAfterClientFeedback(t2).moveOnClientChanges(c2).build());
        if (t2) {
            // T2 has been counting for a while — before the send and before every comment of the test.
            jdbcTemplate.update("UPDATE \"WorkspaceSettings\" SET \"reopenAfterClientFeedbackSince\" = ? WHERE \"workspaceId\" = ?",
                    minutesAgo(180), ws.getId());
        }
        Task task = taskRepository.save(Task.builder().title("Task_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A5).kind(TaskKind.MEDIA).workspaceId(ws.getId())
                .assigneeId(editor.getId()).assignedById(admin.getId())
                .deadline(LocalDateTime.now().plusDays(2).withNano(0)).value(BigDecimal.ZERO).build());
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", task.getId());
        historyRepository.save(TaskStatusHistory.builder().taskId(task.getId())
                .fromStatus(TaskStatusCatalog.REVIEW_A2).toStatus(TaskStatusCatalog.REVIEW_A5)
                .changedByUserId(admin.getId()).source(TaskStatusHistory.Source.INTERNAL)
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON).actorType(TaskStatusHistory.ActorType.USER)
                .createdAt(minutesAgo(120)).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/")
                .depth(0).systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(folder.getId()).workspaceId(ws.getId())
                .taskId(task.getId()).name("cut_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(editor.getId()).build());
        ReviewVersion v1 = version(ws, asset, editor, 1);
        asset.setCurrentVersionId(v1.getId());
        asset = assetRepository.save(asset);
        ShareLink link = shareLinkRepository.save(ShareLink.builder().slug("s-" + UUID.randomUUID())
                .workspaceId(ws.getId()).taskId(task.getId()).name("CLIENT_BOARD").createdById(admin.getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), link.getId(), asset.getId());
        return new Scene(ws, admin, editor, taskRepository.findById(task.getId()).orElseThrow(), asset, v1.getId(), link);
    }

    private ReviewVersion version(Workspace ws, ReviewAsset asset, User uploader, int number) {
        return versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(number)
                .workspaceId(ws.getId()).fileName("v" + number + ".mp4").mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4").sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(uploader.getId()).build());
    }

    private User member(Workspace ws, WorkspaceRole role) {
        String username = "u_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId())
                .role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private static String guestIp() {
        return "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }

    private static LocalDateTime minutesAgo(long minutes) {
        return LocalDateTime.now().minusMinutes(minutes).withNano(0);
    }

    /** The client comments on {@code /r/} — the real endpoint, inline identity. Returns the response's data. */
    private JsonNode clientComment(Scene s, String body) throws Exception {
        return guestComment(s.link(), s.head(), body);
    }

    /** A guest comments through {@code link} — the real endpoint, inline identity. Returns the response's data. */
    private JsonNode guestComment(ShareLink link, String versionId, String body) throws Exception {
        MvcResult result = mockMvc.perform(post(BASE + link.getSlug() + "/comments").with(csrf())
                        .header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", versionId, "body", body,
                                "guestName", "Client", "guestEmail", "client@example.com"))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    /** A staff member's PUBLIC comment on the head (visible to the client) — must never count for T2. */
    private String staffComment(Scene s, LocalDateTime at) {
        String id = commentRepository.save(ReviewComment.builder().versionId(s.head()).body("we'll fix that")
                .authorId(s.admin().getId()).internal(false).build()).getId();
        backdate(id, at);
        return id;
    }

    private void backdate(String commentId, LocalDateTime at) {
        jdbcTemplate.update("UPDATE \"ReviewComment\" SET \"createdAt\" = ? WHERE id = ?", at, commentId);
    }

    private void clientDecides(Scene s, String decision) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("versionId", s.head());
        body.put("decision", decision);
        body.put("guestName", "Client");
        body.put("guestEmail", "client@example.com");
        mockMvc.perform(post(BASE + s.link().getSlug() + "/decision").with(csrf())
                        .header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    private JsonNode content(Scene s) throws Exception {
        return content(s.link());
    }

    private JsonNode content(ShareLink link) throws Exception {
        MvcResult result = mockMvc.perform(get(BASE + link.getSlug() + "/content")
                        .header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    /** The page's reopen time, null when absent. */
    private static Instant reopensAt(JsonNode node) {
        JsonNode at = node.path("reopensAt");
        return at.isMissingNode() || at.isNull() ? null : Instant.parse(at.asString());
    }

    private static Instant plus30(LocalDateTime serverTime) {
        return serverTime.plusMinutes(30).atZone(ZoneId.systemDefault()).toInstant();
    }

    private static String vietnam(LocalDateTime serverTime) {
        return serverTime.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneId.of("Asia/Ho_Chi_Minh")).format(HH_MM);
    }

    private void patchSettings(Scene s, String json) throws Exception {
        mockMvc.perform(patch("/api/v1/workspaces/" + s.ws().getId() + "/settings").with(csrf())
                        .header("Authorization", auth(s.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk());
    }

    private Task reload(Scene s) {
        return taskRepository.findById(s.task().getId()).orElseThrow();
    }

    private List<TaskStatusHistory> t2Rows(Scene s) {
        return historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).stream()
                .filter(h -> h.getTrigger() == TaskStatusHistory.Trigger.CLIENT_SILENCE)
                .toList();
    }

    private List<Notification> t2Notices(Scene s, User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && s.task().getId().equals(n.getTaskId())
                        && TITLE.equals(n.getTitle()))
                .toList();
    }

    private void awaitUntil(String what, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Not within 15s: " + what);
    }

    private void assertNoReopen(Scene s, String status) {
        runJob();
        assertEquals(status, reload(s).getStatus());
        assertTrue(t2Rows(s).stream().noneMatch(h -> h.getOutcome() == TaskStatusHistory.Outcome.CHANGED),
                () -> t2Rows(s).toString());
    }

    // ================================================================================ AC31

    /**
     * AC31: comments at 14:00 and 14:10, nothing pressed — at 14:40 the task is A6, once: one notice each for editor and
     * manager, one history row (CLIENT_SILENCE, T2, "last client comment 14:10, fired 14:40"), and the page showed 14:40
     * from the first comment on.
     */
    @Test
    void ac31_quietClientCommentsReopenTheTaskThirtyMinutesAfterTheLastOne() throws Exception {
        Scene s = sentScene(true, true);

        JsonNode first = clientComment(s, "logo too small");
        Instant shown = reopensAt(first);
        assertNotNull(shown, "the page shows the reopen time from the first comment on");
        assertTrue(shown.isAfter(Instant.now().plusSeconds(29 * 60)) && shown.isBefore(Instant.now().plusSeconds(31 * 60)),
                shown::toString);
        String c1 = first.path("id").asString();
        String c2 = clientComment(s, "and the music is loud").path("id").asString();
        LocalDateTime at1 = minutesAgo(15);
        LocalDateTime at2 = minutesAgo(5);
        backdate(c1, at1);
        backdate(c2, at2);

        // Each new comment restarted the 30 minutes: the page shows the LAST one + 30, on the board and on the cut.
        JsonNode page = content(s);
        assertEquals(plus30(at2), reopensAt(page));
        assertEquals(plus30(at2), reopensAt(page.path("assets").get(0)));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);

        // 30 minutes after the last comment.
        LocalDateTime last = minutesAgo(35);
        backdate(c1, minutesAgo(45));
        backdate(c2, last);
        runJob();

        Task reopened = reload(s);
        assertEquals(TaskStatusCatalog.REVIEW_A6, reopened.getStatus());
        assertEquals("CHANGES", reopened.getClientReview());
        assertEquals(s.task().getDeadline(), reopened.getDeadline(), "R3': the deadline stays");
        List<TaskStatusHistory> rows = t2Rows(s);
        assertEquals(1, rows.size(), rows::toString);
        TaskStatusHistory row = rows.get(0);
        assertEquals(TaskStatusHistory.Outcome.CHANGED, row.getOutcome());
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A6, row.getToStatus());
        assertEquals(TaskStatusHistory.SwitchCode.T2, row.getSwitchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, row.getActorType());
        assertEquals(s.head(), row.getVersionId());
        assertEquals(1, row.getVersionNumber());
        assertTrue(row.getReason().startsWith("Auto: reopened after new feedback (last client comment " + vietnam(last)
                + ", fired "), row.getReason());
        // The notes stay where they were: comments on the cut, open.
        assertEquals(2, commentRepository.findAllById(List.of(c1, c2)).stream()
                .filter(c -> c.getDeletedAt() == null && c.getResolvedAt() == null).count());

        awaitUntil("editor told", () -> t2Notices(s, s.editor()).size() == 1);
        awaitUntil("manager told", () -> t2Notices(s, s.admin()).size() == 1);
        assertNull(reopensAt(content(s)), "nothing waiting any more");

        // R8: the next minutes change nothing and tell nobody again.
        runJob();
        runJob();
        assertEquals(1, t2Rows(s).size());
        assertEquals(1, t2Notices(s, s.editor()).size());
        assertEquals(1, t2Notices(s, s.admin()).size());
    }

    // ================================================================================ W7: the staff side

    /** The staff review page's read of the task ({@code GET /tasks/{id}/review-asset}) as {@code user}. */
    private JsonNode staffReviewAsset(Scene s, User user) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/tasks/" + s.task().getId() + "/review-asset")
                        .header("Authorization", auth(user)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    /**
     * W7 — the staff review page gets the server's reopen time, the same reading the job fires on and the client's page
     * shows (not an estimate from comment times): absent before any client comment, the client's time while the window is
     * open (for the editor too), absent again once the client decided.
     */
    @Test
    void theStaffReviewPageShowsTheSameReopenTimeAsTheClientPage() throws Exception {
        Scene s = sentScene(true, true);
        assertNull(reopensAt(staffReviewAsset(s, s.admin())), "nothing waiting yet");

        String c1 = clientComment(s, "logo too small").path("id").asString();
        LocalDateTime at = minutesAgo(10);
        backdate(c1, at);
        // A staff comment after it changes nothing (T2 counts the client's notes only).
        staffComment(s, minutesAgo(2));

        assertEquals(plus30(at), reopensAt(content(s)));
        assertEquals(plus30(at), reopensAt(staffReviewAsset(s, s.admin())), "the manager reads the client's time");
        assertEquals(plus30(at), reopensAt(staffReviewAsset(s, s.editor())), "the editor's review page too");

        clientDecides(s, "REQUEST_CHANGES");
        assertNull(reopensAt(staffReviewAsset(s, s.admin())), "the client decided: nothing waiting any more");
    }

    /** W7 — T2 not in effect (T2 off, or C2 off): the staff page gets no reopen time, exactly like the client's page. */
    @Test
    void theStaffReviewPageShowsNoReopenTimeWhileT2IsNotInEffect() throws Exception {
        Scene t2Off = sentScene(false, true);
        clientComment(t2Off, "logo too small");
        assertNull(reopensAt(staffReviewAsset(t2Off, t2Off.admin())));

        Scene c2Off = sentScene(true, false);
        clientComment(c2Off, "logo too small");
        assertNull(reopensAt(staffReviewAsset(c2Off, c2Off.admin())));
    }

    /**
     * W7 / §14 "trong trình phát": the player's history of the cut carries the task's rows with every v2 field — the T2
     * reopen (system, T2, the client's silence, v1, its reason) and the client's late click skipped (the client named;
     * their email for managers only) — next to the cut's own activity line for the same click.
     */
    @Test
    void thePlayersHistoryCarriesTheT2ReopenAndTheClientsSkippedClickWithEveryV2Field() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();
        backdate(c1, minutesAgo(40));
        runJob();
        clientDecides(s, "REQUEST_CHANGES");

        JsonNode asAdmin = assetHistory(s, s.admin());
        JsonNode reopen = only(asAdmin, line -> "TASK_STATUS".equals(line.path("type").asString())
                && "CLIENT_SILENCE".equals(line.path("trigger").asString()));
        assertEquals("CHANGED", reopen.path("outcome").asString());
        assertEquals(TaskStatusCatalog.REVIEW_A5, reopen.path("fromStatus").asString());
        assertEquals(TaskStatusCatalog.REVIEW_A6, reopen.path("toStatus").asString());
        assertEquals("T2", reopen.path("switchCode").asString());
        assertEquals("SYSTEM", reopen.path("actorType").asString());
        assertEquals(s.head(), reopen.path("versionId").asString());
        assertEquals(1, reopen.path("versionNumber").asInt());
        assertTrue(reopen.path("reason").asString().startsWith("Auto: reopened after new feedback"), reopen::toString);

        JsonNode click = only(asAdmin, line -> "TASK_STATUS".equals(line.path("type").asString())
                && "CLIENT_REQUEST_CHANGES".equals(line.path("trigger").asString()));
        assertEquals("SKIPPED", click.path("outcome").asString());
        assertEquals("ALREADY_IN_STATE", click.path("skipReason").asString());
        assertEquals("CLIENT", click.path("actorType").asString());
        assertEquals("Client", click.path("actorName").asString());
        assertEquals("client@example.com", click.path("actorEmail").asString(), "a manager sees the client's email");

        JsonNode decision = only(asAdmin, line -> "GUEST_DECISION_CHANGES_REQUESTED".equals(line.path("type").asString()));
        assertEquals("CLIENT", decision.path("actorType").asString());
        assertEquals("Client", decision.path("actorName").asString());
        assertEquals("client@example.com", decision.path("actorEmail").asString());
        assertEquals(1, decision.path("versionNumber").asInt());

        // The editor reads the same lines without the client's email.
        JsonNode asEditor = assetHistory(s, s.editor());
        assertEquals(asAdmin.size(), asEditor.size());
        for (JsonNode line : asEditor) {
            assertTrue(line.path("actorEmail").isNull(), line::toString);
        }
    }

    private JsonNode assetHistory(Scene s, User user) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/review/assets/" + s.asset().getId() + "/status-history")
                        .header("Authorization", auth(user)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private static JsonNode only(JsonNode lines, java.util.function.Predicate<JsonNode> match) {
        List<JsonNode> found = new java.util.ArrayList<>();
        for (JsonNode line : lines) {
            if (match.test(line)) {
                found.add(line);
            }
        }
        assertEquals(1, found.size(), lines::toString);
        return found.get(0);
    }

    // ================================================================================ AC32 / AC33

    /** AC32: the client presses Request changes at 14:20 — A6 at once (V5); no second reopen at 14:40. */
    @Test
    void ac32_requestChangesReopensAtOnceAndTheTimerNeverFires() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();

        clientDecides(s, "REQUEST_CHANGES");
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(s).getStatus());
        assertNull(reopensAt(content(s)));

        backdate(c1, minutesAgo(40));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A6);
        assertTrue(t2Rows(s).isEmpty(), "the window closed with the click — nothing for the timer to do");
    }

    /** AC33: the client presses Approve — the timer is cancelled and the task stays A5 (V8). */
    @Test
    void ac33_approveCancelsTheTimerAndTheTaskStaysA5() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "looks fine except the end card").path("id").asString();

        clientDecides(s, "APPROVE");
        assertEquals("APPROVED", reload(s).getClientReview());
        assertNull(reopensAt(content(s)));

        backdate(c1, minutesAgo(40));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
        assertTrue(t2Rows(s).isEmpty());
    }

    // ================================================================================ AC34 / AC35 / AC51 / AC52 (switches)

    /** AC34: T2 on but C2 off — T2 is shown greyed (not effective) and does nothing; the page shows no time. */
    @Test
    void ac34_withC2OffT2IsInert() throws Exception {
        Scene s = sentScene(true, false);
        mockMvc.perform(get("/api/v1/workspaces/" + s.ws().getId() + "/settings").header("Authorization", auth(s.admin())))
                .andExpect(jsonPath("$.data.reopenAfterClientFeedback").value(true))
                .andExpect(jsonPath("$.data.reopenAfterClientFeedbackEffective").value(false));

        JsonNode comment = clientComment(s, "logo too small");
        assertTrue(comment.path("reopensAt").isMissingNode(), comment::toString);
        assertNull(reopensAt(content(s)));
        backdate(comment.path("id").asString(), minutesAgo(40));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
        assertTrue(t2Rows(s).isEmpty());
    }

    /** AC35: T2 off — a client comment is only a comment: the task does not move, the page shows no time. */
    @Test
    void ac35_withT2OffAClientCommentIsOnlyAComment() throws Exception {
        Scene s = sentScene(false, true);

        JsonNode comment = clientComment(s, "logo too small");
        assertTrue(comment.path("reopensAt").isMissingNode(), comment::toString);
        assertNull(reopensAt(content(s)));
        backdate(comment.path("id").asString(), minutesAgo(40));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
        assertTrue(t2Rows(s).isEmpty());
        assertTrue(t2Notices(s, s.editor()).isEmpty());
    }

    /** AC51 / §7.1: switching T2 on never acts on comments written before — only comments after the switch count. */
    @Test
    void ac51_switchingT2OnDoesNotActOnEarlierComments() throws Exception {
        Scene s = sentScene(false, true);
        String old = clientComment(s, "written while T2 was off").path("id").asString();
        backdate(old, minutesAgo(90));

        patchSettings(s, "{\"reopenAfterClientFeedback\":true}");

        assertNull(reopensAt(content(s)), "the earlier comment does not count");
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
        assertTrue(t2Rows(s).isEmpty());

        // From now on a comment counts.
        assertNotNull(reopensAt(clientComment(s, "one more thing")));
        assertNotNull(reopensAt(content(s)));
    }

    /**
     * AC52 / R12: a window is pending, the admin switches T2 off — cancelled, the task never reopens; switching T2 back on
     * does not revive it (the comments were written before T2 started counting again).
     */
    @Test
    void ac52_switchingT2OffCancelsAPendingWindow() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();
        assertNotNull(reopensAt(content(s)));

        patchSettings(s, "{\"reopenAfterClientFeedback\":false}");
        assertNull(reopensAt(content(s)));
        backdate(c1, minutesAgo(40));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);

        patchSettings(s, "{\"reopenAfterClientFeedback\":true}");
        assertNull(reopensAt(content(s)));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
        assertTrue(t2Rows(s).isEmpty());
    }

    /** R12 for C2: switching C2 off also cancels the pending window (T2 needs C2). */
    @Test
    void switchingC2OffCancelsAPendingWindowToo() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();

        patchSettings(s, "{\"moveOnClientChanges\":false}");
        assertNull(reopensAt(content(s)));
        backdate(c1, minutesAgo(40));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
    }

    // ================================================================================ what counts

    /** §7.2 T2 step 6: staff comments never count and never restart the 30 minutes. */
    @Test
    void staffCommentsNeitherCountNorRestartTheTimer() throws Exception {
        Scene s = sentScene(true, true);
        staffComment(s, minutesAgo(40));
        assertNull(reopensAt(content(s)), "a staff comment alone opens no window");
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);

        String client = clientComment(s, "logo too small").path("id").asString();
        LocalDateTime clientAt = minutesAgo(35);
        backdate(client, clientAt);
        staffComment(s, minutesAgo(5));
        assertEquals(plus30(clientAt), reopensAt(content(s)), "the staff reply did not move the time");

        runJob();
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(s).getStatus());
        assertTrue(t2Rows(s).get(0).getReason().contains("last client comment " + vietnam(clientAt)),
                t2Rows(s).get(0).getReason());
    }

    /**
     * §7.2 T2 step 6 (W3 fix): a guest on ANOTHER link of the same cut — a staff-made link for a director or a
     * subcontractor — is not the client. Their notes neither open nor restart the window, and their page (the comment's
     * answer and the board) is never told the task will reopen. Before, any guest comment on the sent head counted.
     */
    @Test
    void aGuestOnAStaffMadeLinkOfTheSameCutIsNotTheClient() throws Exception {
        Scene s = sentScene(true, true);
        ShareLink staffLink = shareLinkRepository.save(ShareLink.builder().slug("staff-" + UUID.randomUUID())
                .workspaceId(s.ws().getId()).name("for the director").createdById(s.admin().getId())
                .allowComments(true).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), staffLink.getId(), s.asset().getId());

        JsonNode director = guestComment(staffLink, s.head(), "make it pop");
        assertNull(reopensAt(director), "no promise on a staff-made link");
        backdate(director.path("id").asString(), minutesAgo(40));
        assertNull(reopensAt(content(s)), "a staff-made link's guest opens no window");
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);

        // The client's own note opens the window; a later note through the staff link does not restart it.
        String client = clientComment(s, "logo too small").path("id").asString();
        LocalDateTime clientAt = minutesAgo(35);
        backdate(client, clientAt);
        JsonNode later = guestComment(staffLink, s.head(), "and louder");
        assertNull(reopensAt(later), "the staff link's guest is not told, even with the client's window open");
        backdate(later.path("id").asString(), minutesAgo(2));
        assertEquals(plus30(clientAt), reopensAt(content(s)));
        assertNull(reopensAt(content(staffLink)), "the staff link's board shows no reopen time");

        runJob();
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(s).getStatus());
        assertTrue(t2Rows(s).get(0).getReason().contains("last client comment " + vietnam(clientAt)),
                t2Rows(s).get(0).getReason());
    }

    /** §7.2 T2 step 6: once the agency closes comments on the client link, nothing there counts — a pending window closes. */
    @Test
    void closingCommentsOnTheClientLinkClosesAPendingWindow() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();
        backdate(c1, minutesAgo(40));
        jdbcTemplate.update("UPDATE \"ShareLink\" SET \"allowComments\" = false WHERE id = ?", s.link().getId());

        assertTrue(reopenService.reopensAt(List.of(s.task().getId())).isEmpty());
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
    }

    /** §7.2 T2 step 6: only the version awaiting the client counts — a note on an older cut does not. */
    @Test
    void aCommentOnAnOlderVersionDoesNotCount() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "on v1").path("id").asString();
        // v2 becomes the head the link shows (as after a re-send); the note stays on v1.
        ReviewVersion v2 = version(s.ws(), s.asset(), s.editor(), 2);
        jdbcTemplate.update("UPDATE \"ReviewAsset\" SET \"currentVersionId\" = ? WHERE id = ?", v2.getId(), s.asset().getId());
        backdate(c1, minutesAgo(40));

        assertNull(reopensAt(content(s)));
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
    }

    // ================================================================================ the task leaves A5 / the link dies

    /** §7.2 T2 step 5: a new cut (V7) takes the task out of A5 — the window closes, no reopen. */
    @Test
    void aNewCutWhileWaitingClosesTheWindow() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();
        backdate(c1, minutesAgo(40));

        ReviewVersion v2 = version(s.ws(), s.asset(), s.editor(), 2);
        jdbcTemplate.update("UPDATE \"ReviewAsset\" SET \"currentVersionId\" = ? WHERE id = ?", v2.getId(), s.asset().getId());
        taskSyncService.syncTaskOnVersionReady(s.ws().getId(), s.asset().getId(), v2.getId(), s.editor().getId());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s).getStatus(), "V7: link revoked, back to internal review");

        assertNoReopen(s, TaskStatusCatalog.REVIEW_A2);
        assertTrue(t2Rows(s).isEmpty());
    }

    /** §7.2 T2 step 5: the manager revoked the client link — nothing is awaiting the client any more. */
    @Test
    void aRevokedClientLinkClosesTheWindow() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();
        backdate(c1, minutesAgo(40));
        jdbcTemplate.update("UPDATE \"ShareLink\" SET \"revokedAt\" = ? WHERE id = ?", LocalDateTime.now(), s.link().getId());

        assertTrue(reopenService.reopensAt(List.of(s.task().getId())).isEmpty());
        assertNoReopen(s, TaskStatusCatalog.REVIEW_A5);
    }

    // ================================================================================ §15 race (R7/R8)

    /**
     * §15 "Hẹn giờ T2 đến đúng lúc khách bấm": the job read the window, then the client's Request changes won — the timer
     * is skipped quietly with ONE history row (a replay adds none), and the client's V5 move stands.
     */
    @Test
    void whenTheClientsClickWinsTheTimerIsSkippedWithOneRow() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();
        backdate(c1, minutesAgo(40));
        ClientFeedbackReopenService.Window due = reopenService.dueWindows(500).stream()
                .filter(w -> w.taskId().equals(s.task().getId())).findFirst().orElseThrow();
        assertEquals(c1, due.commentId());

        clientDecides(s, "REQUEST_CHANGES");
        assertFalse(reopenService.reopen(due));
        assertFalse(reopenService.reopen(due));

        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(s).getStatus());
        List<TaskStatusHistory> rows = t2Rows(s);
        assertEquals(1, rows.size(), rows::toString);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, rows.get(0).getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.ALREADY_IN_STATE, rows.get(0).getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.T2, rows.get(0).getSwitchCode());
        assertTrue(t2Notices(s, s.editor()).isEmpty());
    }

    /** The other way round: the timer won, then the client presses Request changes — A6 stays, V5 records its skip. */
    @Test
    void whenTheTimerWinsTheClientsLateClickChangesNothing() throws Exception {
        Scene s = sentScene(true, true);
        String c1 = clientComment(s, "logo too small").path("id").asString();
        backdate(c1, minutesAgo(40));
        runJob();
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(s).getStatus());

        clientDecides(s, "REQUEST_CHANGES");

        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(s).getStatus());
        List<TaskStatusHistory> all = historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId());
        assertEquals(1, all.stream().filter(h -> h.getOutcome() == TaskStatusHistory.Outcome.CHANGED
                && TaskStatusCatalog.REVIEW_A6.equals(h.getToStatus())).count(), all::toString);
        assertTrue(all.stream().anyMatch(h -> h.getTrigger() == TaskStatusHistory.Trigger.CLIENT_REQUEST_CHANGES
                && h.getOutcome() == TaskStatusHistory.Outcome.SKIPPED
                && h.getSkipReason() == TaskStatusHistory.SkipReason.ALREADY_IN_STATE), all::toString);
    }
}
