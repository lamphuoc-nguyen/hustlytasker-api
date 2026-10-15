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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.entity.ClientDeliveryStatus;
import xyz.hustlytasker.clientchannel.entity.ClientMessageDelivery;
import xyz.hustlytasker.clientchannel.repository.ClientMessageDeliveryRepository;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.GuestSubscription;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.media.MuxSignatureVerifier;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.scheduler.TaskDeadlineScheduler;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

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
 * Status automation v2, wave 7 — the acceptance rows of spec §17 that no earlier test proved end to end (see
 * {@code status-automation/AC-MATRIX.md}). Each test walks the real endpoints on Postgres, with the switches the owner
 * decided (2026-10-04: every switch off by default — a test turns on what it exercises):
 * <ul>
 *   <li>AC1 — the C1 move shows the client nothing (no client link, "Copy client link" refused, no client message);</li>
 *   <li>AC8 — Confirm fix done on a VIDEO task's review page: A3 → A4, every open note resolved, the manager told;</li>
 *   <li>AC16 — after the client approved on {@code /r/}: the editor still cannot complete, the admin can — deadline
 *       cleared, pay moves from pending to completed, the editor's wage notice, the client's "Completed";</li>
 *   <li>AC20 — a cut Mux fails: the task stays where it is (also with the client holding the link), the uploader is told;</li>
 *   <li>AC22 — Submit for review and the editor's own drag keep the deadline (C1 off);</li>
 *   <li>AC26 — an admin moves a past-deadline task back to production: the response says the deadline passed (the web
 *       prompt's input), the deadline is not changed by the system, the next sweep marks it Overdue unless a new one is set;</li>
 *   <li>AC47 — C1 + T1 + T5 in one save: one admin-log row each, all three in force at once;</li>
 *   <li>AC53 — a switched-off automation leaves exactly one skip row naming its switch, also when the event is replayed.</li>
 * </ul>
 * Nothing here reaches a real person: mail goes to a mocked {@link JavaMailSender}, client channels run in mock mode.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class StatusAutomationAcceptanceIntegrationTest {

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

    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final String CLIENT_BOARD = "CLIENT_BOARD";
    private static final String LINK = "https://drive.example.com/w7-cut";

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private AutomationSwitches automationSwitches;
    @Autowired private TaskRepository taskRepository;
    @Autowired private xyz.hustlytasker.payroll.repository.PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private TaskDeadlineScheduler deadlineScheduler;
    @Autowired private TaskSyncService taskSyncService;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private GuestSubscriptionRepository guestSubscriptionRepository;
    @Autowired private ClientMessageDeliveryRepository deliveryRepository;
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

    private record Team(Profile profile, Workspace ws, User admin, User editor) {
    }

    private record Cut(ReviewAsset asset, ReviewVersion version) {
    }

    // ================================================================================================== AC1

    /**
     * AC1 "Khách không thấy gì": C1 moves the task to A2 by itself — and that is all. No client link exists for the task,
     * "Copy client link" refuses a task that was never sent (1561), and no client message went out.
     */
    @Test
    void ac1_aReadyCutMovesTheTaskToA2ButPutsNothingInFrontOfTheClient() throws Exception {
        Team t = team(true);
        LocalDateTime deadline = vietnamNow().plusDays(2).withNano(0);
        Task task = task(t, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA, deadline, null);

        String v1 = uploadTaskVideoUntilProcessing(t.editor(), t.ws(), task, "first.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);

        Task moved = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, moved.getStatus());
        assertEquals(deadline, moved.getDeadline(), "AC1/AC22: the deadline stays");
        assertNull(moved.getClientReview(), "never marked as sent");
        assertTrue(shareLinkRepository.findAll().stream().noneMatch(l -> task.getId().equals(l.getTaskId())),
                "no client link was minted for the task");
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/share").with(csrf())
                        .header("Authorization", bearer(t.admin())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1561));
        Thread.sleep(300);
        assertTrue(deliveries(task).isEmpty(), "no client message for an internal move");
    }

    // ================================================================================================== AC8

    /**
     * AC8 on a video task (the review page's Confirm fix done, not the document endpoint): A3 → A4 in the editor's name,
     * every open note on the cut resolved (staff-internal and public), the assigning manager told by app + email, the
     * editor (the actor) told nothing.
     */
    @Test
    void ac8_confirmFixDoneOnAVideoTaskMovesA3ToA4ResolvesTheNotesAndTellsTheManager() throws Exception {
        Team t = team(false);
        Task task = task(t, TaskStatusCatalog.REVIEW_A3, TaskKind.MEDIA, vietnamNow().plusDays(3).withNano(0), null);
        Cut cut = readyCut(t, task);
        ReviewComment internalNote = commentRepository.save(ReviewComment.builder().versionId(cut.version().getId())
                .body("Trim the intro").authorId(t.admin().getId()).internal(true).build());
        ReviewComment publicNote = commentRepository.save(ReviewComment.builder().versionId(cut.version().getId())
                .body("Logo too small").authorId(t.admin().getId()).internal(false).build());

        mockMvc.perform(post("/api/v1/review/assets/" + cut.asset().getId() + "/confirm-fix").with(csrf())
                        .header("Authorization", bearer(t.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A4));

        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(task).getStatus());
        assertNotNull(commentRepository.findById(internalNote.getId()).orElseThrow().getResolvedAt());
        assertNotNull(commentRepository.findById(publicNote.getId()).orElseThrow().getResolvedAt());
        TaskStatusHistory row = lastRow(task);
        assertEquals(TaskStatusHistory.Outcome.CHANGED, row.getOutcome());
        assertEquals(TaskStatusCatalog.REVIEW_A3, row.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.getToStatus());
        assertEquals(t.editor().getId(), row.getChangedByUserId());

        awaitUntil("the manager is told the fix is in", () -> titled(t.admin(), "Internal feedback fixed").size() == 1);
        Notification told = titled(t.admin(), "Internal feedback fixed").get(0);
        assertEquals(task.getId(), told.getTaskId());
        assertNotNull(told.getEmailSentAt(), "§11: App + email for the manager");
        Thread.sleep(200);
        assertTrue(rowsAbout(t.editor(), task).isEmpty(), "11-G1: never the editor who pressed it");
    }

    // ================================================================================================== AC16

    /**
     * AC14 → AC15 → AC16 in one go: sent (A5), the client approves on {@code /r/} — the task stays A5. The editor cannot
     * complete it from the review page (1130). The admin confirms: Completed, the deadline cleared, the task's value moves
     * from pending to completed pay on the payroll, the editor's "Task completed" carries the wage (app + email) and the
     * client who follows the cut hears "Completed" (the task was shown to them).
     */
    @Test
    void ac16_afterTheClientApprovesOnlyTheAdminCompletes_deadlineClearedPayCountedEditorAndClientTold() throws Exception {
        Team t = team(false);
        BigDecimal wage = new BigDecimal("750000");
        // Payroll period round A: pay is counted per period — the task sits in the workspace's OPEN period.
        String periodId = payrollPeriodRepository.save(xyz.hustlytasker.payroll.entity.PayrollPeriod.builder()
                .workspaceId(t.ws().getId()).profileId(t.profile().getId()).name("October 2026").build()).getId();
        Task task = taskRepository.save(Task.builder().title("AC16 " + UUID.randomUUID()).workspaceId(t.ws().getId())
                .payrollPeriodId(periodId)
                .profileId(t.profile().getId()).status(TaskStatusCatalog.REVIEW_A2).kind(TaskKind.MEDIA)
                .assigneeId(t.editor().getId()).assignedById(t.admin().getId())
                .deadline(vietnamNow().plusDays(5).withNano(0)).value(wage).wageVND(wage)
                .isArchived(false).version(0).build());
        Cut cut = readyCut(t, task);
        String follower = "follower-" + UUID.randomUUID() + "@client.example";
        follow(t, follower, cut.asset());

        mockMvc.perform(post("/api/v1/review/assets/" + cut.asset().getId() + "/approve-send").with(csrf())
                        .header("Authorization", bearer(t.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
        JsonNode before = payrollRow(t, t.editor(), periodId);
        assertAmount(wage, before.get("pendingRevenue"));
        assertAmount(BigDecimal.ZERO, before.get("completedRevenue"));

        // AC14: the client approves on the review link — the task stays A5, approved.
        ShareLink link = shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(task.getId(), CLIENT_BOARD).orElseThrow();
        guestDecision(link, cut.version().getId(), "APPROVE", "Client", "approver-" + UUID.randomUUID() + "@client.example")
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(task).getStatus());
        assertEquals("APPROVED", reload(task).getClientReview());

        // AC15 on the review page's path: the editor cannot confirm completion.
        mockMvc.perform(post("/api/v1/review/tasks/" + task.getId() + "/confirm-complete").with(csrf())
                        .header("Authorization", bearer(t.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1130));
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(task).getStatus());

        // AC16: the admin confirms.
        mockMvc.perform(post("/api/v1/review/tasks/" + task.getId() + "/confirm-complete").with(csrf())
                        .header("Authorization", bearer(t.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.COMPLETED));

        Task done = reload(task);
        assertEquals(TaskStatusCatalog.COMPLETED, done.getStatus());
        assertNull(done.getDeadline(), "R3': Completed clears the deadline");
        TaskStatusHistory row = lastRow(task);
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.getFromStatus());
        assertEquals(TaskStatusCatalog.COMPLETED, row.getToStatus());
        assertEquals(t.admin().getId(), row.getChangedByUserId());

        JsonNode after = payrollRow(t, t.editor(), periodId);
        assertAmount(wage, after.get("completedRevenue"));
        assertAmount(BigDecimal.ZERO, after.get("pendingRevenue"));

        awaitUntil("the editor hears it is completed", () -> titled(t.editor(), "Task completed").size() == 1);
        Notification congrats = titled(t.editor(), "Task completed").get(0);
        assertTrue(congrats.getBody().contains("Your wage for this task: 750,000 VND."), congrats.getBody());
        assertNotNull(congrats.getEmailSentAt(), "11-11: the wage goes by email");

        List<ClientMessageDelivery> completed = settled(task, ClientMessageKind.COMPLETED, 1);
        assertEquals(Set.of("EMAIL|" + follower), keys(completed));
        assertTrue(completed.stream().allMatch(d -> d.getStatus() != ClientDeliveryStatus.FAILED), completed::toString);
    }

    // ================================================================================================== AC20

    /**
     * AC20: Mux reports the cut failed — the task keeps its status (C1 on, so a READY would have moved it), no move is
     * recorded, the uploader is asked to upload again, the manager hears nothing.
     */
    @Test
    void ac20_aFailedCutLeavesTheTaskWhereItWasAndAsksTheUploaderToUploadAgain() throws Exception {
        Team t = team(true);
        Task task = task(t, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA, null, null);

        String v1 = uploadTaskVideoUntilProcessing(t.editor(), t.ws(), task, "broken.mp4");
        sendErrored(v1, "Input file is corrupted");
        awaitUntil("the cut is FAILED", () -> versionRepository.findById(v1)
                .map(v -> v.getPipelineStatus() == ReviewPipelineStatus.FAILED).orElse(false));

        awaitUntil("the uploader is told", () -> ofType(t.editor(), NotificationType.VIDEO_VERSION_FAILED).size() == 1);
        assertEquals(task.getId(), ofType(t.editor(), NotificationType.VIDEO_VERSION_FAILED).get(0).getTaskId());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).stream()
                .noneMatch(h -> h.getOutcome() == TaskStatusHistory.Outcome.CHANGED), "nothing moved");
        assertTrue(ofType(t.admin(), NotificationType.TASK_STATUS_CHANGED).isEmpty(), "no status notice for the manager");
    }

    /**
     * AC20 while the client holds the link (A5): a new cut that FAILS is not a new version in front of anyone — the task
     * stays A5, the client link stays live (R5/V7 only act on a READY cut), the head stays the sent cut.
     */
    @Test
    void ac20_aFailedNewCutWhileTheClientHoldsTheLinkLeavesTheTaskAndTheLink() throws Exception {
        Team t = team(true);
        Task task = task(t, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA, null, null);
        String v1 = uploadTaskVideoUntilProcessing(t.editor(), t.ws(), task, "sent.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);
        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        mockMvc.perform(post("/api/v1/review/assets/" + assetId + "/approve-send").with(csrf())
                        .header("Authorization", bearer(t.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
        ShareLink link = shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(task.getId(), CLIENT_BOARD).orElseThrow();
        int rowsBefore = historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size();

        String v2 = uploadTaskVideoUntilProcessing(t.editor(), t.ws(), task, "sent.mp4");
        assertEquals(assetId, versionRepository.findById(v2).orElseThrow().getAssetId(), "a new version of the sent cut");
        sendErrored(v2, "Input file is corrupted");
        awaitUntil("the new cut is FAILED", () -> versionRepository.findById(v2)
                .map(v -> v.getPipelineStatus() == ReviewPipelineStatus.FAILED).orElse(false));
        awaitUntil("the uploader is told", () -> ofType(t.editor(), NotificationType.VIDEO_VERSION_FAILED).size() == 1);

        Task after = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A5, after.getStatus());
        assertEquals("AWAITING", after.getClientReview());
        assertNull(shareLinkRepository.findById(link.getId()).orElseThrow().getRevokedAt(), "the client link stays live");
        assertEquals(v1, assetRepository.findById(assetId).orElseThrow().getCurrentVersionId(), "the head stays the sent cut");
        assertEquals(rowsBefore, historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size());
    }

    // ================================================================================================== AC22

    /**
     * AC22 on the manual paths (every switch off, the default): the editor's Submit for review and the editor's own drag
     * into A2 keep the deadline (R3'). The C1 path is AC1 above / ReviewTaskSyncOnReadyIntegrationTest#ac1.
     */
    @Test
    void ac22_submitForReviewAndTheEditorsDragIntoA2KeepTheDeadline() throws Exception {
        Team t = team(false);
        LocalDateTime deadline = vietnamNow().plusDays(4).withNano(0);
        Task submitted = task(t, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA, deadline, null);
        Task dragged = task(t, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA, deadline, null);

        mockMvc.perform(post("/api/v1/tasks/" + submitted.getId() + "/submit").with(csrf())
                        .header("Authorization", bearer(t.editor())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("version", reload(submitted).getVersion(), "productLink", LINK))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A2));
        move(t.editor(), dragged, TaskStatusCatalog.REVIEW_A2, "DRAG").andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(submitted).getStatus());
        assertEquals(deadline, reload(submitted).getDeadline(), "Submit for review keeps the deadline");
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(dragged).getStatus());
        assertEquals(deadline, reload(dragged).getDeadline(), "the editor's drag keeps the deadline");
    }

    // ================================================================================================== AC26

    /**
     * AC26: the manager moves an A2 task back to In progress after its deadline passed. The response says
     * {@code deadlinePassed} (what the web's "Set a new deadline?" prompt reads), the system does not touch the deadline
     * (§16), and — with C3 on — the next sweep marks the task Overdue unless a new deadline was saved (§9.6). A second
     * task given a new deadline right after the move is left alone.
     */
    @Test
    void ac26_movingAPastDeadlineTaskBackToProductionFlagsItForANewDeadline() throws Exception {
        Team t = team(true);
        LocalDateTime passed = vietnamNow().minusDays(1).withNano(0);
        Task keepsOld = task(t, TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, passed, null);
        Task getsNew = task(t, TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, passed, null);

        move(t.admin(), keepsOld, TaskStatusCatalog.IN_PROGRESS, "MENU")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.IN_PROGRESS))
                .andExpect(jsonPath("$.data.deadlinePassed").value(true));
        assertEquals(passed, reload(keepsOld).getDeadline(), "§16: the system never changes a deadline by itself");

        move(t.admin(), getsNew, TaskStatusCatalog.IN_PROGRESS, "DRAG")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deadlinePassed").value(true));
        LocalDateTime fresh = vietnamNow().plusDays(2).withNano(0).withSecond(0);
        mockMvc.perform(patch("/api/v1/tasks/" + getsNew.getId()).with(csrf())
                        .header("Authorization", bearer(t.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("deadline", fresh.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                                "version", reload(getsNew).getVersion()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deadlinePassed").value(false));

        deadlineScheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.OVERDUE, reload(keepsOld).getStatus(), "no new deadline: the next sweep marks it");
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(getsNew).getStatus(), "a new deadline: nothing to mark");
        assertEquals(fresh, reload(getsNew).getDeadline());
    }

    // ================================================================================================== AC47

    /**
     * AC47 with three automation switches (C1, T1, T5) in one Save: one admin-log row each — who, when, from → to — and
     * all three in force at the same moment.
     */
    @Test
    void ac47_threeSwitchesSavedTogetherAreInForceAtOnceWithOneAdminLogRowEach() throws Exception {
        Team t = team(false);

        mockMvc.perform(patch("/api/v1/workspaces/" + t.ws().getId() + "/settings").with(csrf())
                        .header("Authorization", bearer(t.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moveToReviewWhenReady\":true,\"advanceParentOnOutputsApproved\":true,"
                                + "\"remindWhenIdle\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.moveToReviewWhenReady").value(true))
                .andExpect(jsonPath("$.data.advanceParentOnOutputsApproved").value(true))
                .andExpect(jsonPath("$.data.remindWhenIdle").value(true));

        assertTrue(automationSwitches.c1(t.ws().getId()));
        assertTrue(automationSwitches.t1(t.ws().getId()));
        assertTrue(automationSwitches.of(t.ws().getId()).t5().enabled());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT \"actorUserId\", \"createdAt\", "
                + "\"beforeData\"::text AS before, \"afterData\"::text AS after FROM \"AuditLog\" "
                + "WHERE \"workspaceId\" = ? AND action = 'workspace.setting_changed' ORDER BY id", t.ws().getId());
        assertEquals(3, rows.size(), rows::toString);
        for (Map<String, Object> row : rows) {
            assertEquals(t.admin().getId(), row.get("actorUserId"));
            assertNotNull(row.get("createdAt"));
            assertTrue(row.get("before").toString().contains("\"value\": false"), row.toString());
            assertTrue(row.get("after").toString().contains("\"value\": true"), row.toString());
        }
        String all = rows.stream().map(r -> r.get("before").toString()).collect(Collectors.joining("|"));
        assertTrue(all.contains("\"switch\": \"C1\"") && all.contains("\"switch\": \"T1\"") && all.contains("\"switch\": \"T5\""),
                all);
    }

    // ================================================================================================== AC53

    /**
     * AC53 for a switched-off automation: C1 off (the default), a ready cut — exactly ONE history row, a skip naming C1
     * and the version; the same READY processed again by the listener, or redelivered by Mux, adds none (R8).
     */
    @Test
    void ac53_aSwitchedOffAutomationLeavesExactlyOneSkipRowEvenWhenItsEventComesAgain() throws Exception {
        Team t = team(false);
        Task task = task(t, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA, null, null);

        String v1 = uploadTaskVideoUntilProcessing(t.editor(), t.ws(), task, "skip.mp4");
        sendReady(v1);
        awaitReadyEventHandled(v1);

        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, rows.size(), rows::toString);
        TaskStatusHistory skip = rows.get(0);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, skip.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, skip.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C1, skip.getSwitchCode());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, skip.getTrigger());
        assertEquals(v1, skip.getVersionId());

        String assetId = versionRepository.findById(v1).orElseThrow().getAssetId();
        taskSyncService.syncTaskOnVersionReady(t.ws().getId(), assetId, v1, t.editor().getId());
        String again = sendReady(v1);
        awaitUntil("the redelivered READY is processed", () -> webhookEventRepository.findById(again)
                .map(e -> e.getProcessedAt() != null).orElse(false));

        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).size());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
    }

    // ================================================================================================== fixtures

    /** A profile (its admin has profile access, for payroll), a workspace of 10/2026, an ADMIN and an editor (MEMBER). */
    private Team team(boolean coreOn) {
        Profile profile = profileRepository.save(Profile.builder().name("W7_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Tháng 10/2026 W7_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true)
                .cycleMonth(10).cycleYear(2026).build());
        if (coreOn) {
            AutomationSwitchesFixture.coreOn(workspaceSettingsRepository, ws.getId());
        }
        User admin = newUser("w7_admin");
        member(ws, admin, WorkspaceRole.ADMIN);
        xyz.hustlytasker.support.TestAccess.grant(jdbcTemplate, ws.getId(), admin.getId(), "VIEW_MONEY");
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        User editor = newUser("w7_editor");
        member(ws, editor, WorkspaceRole.MEMBER);
        return new Team(profile, ws, admin, editor);
    }

    private Task task(Team t, String status, TaskKind kind, LocalDateTime deadline, BigDecimal value) {
        return taskRepository.save(Task.builder().title("W7_" + UUID.randomUUID()).workspaceId(t.ws().getId())
                .profileId(t.profile().getId()).status(status).kind(kind).assigneeId(t.editor().getId())
                .assignedById(t.admin().getId()).deadline(deadline).value(value == null ? BigDecimal.ZERO : value)
                .isArchived(false).version(0).build());
    }

    /** A cut of the task on the review page: its folder, the asset, and a READY v1 as the head. */
    private Cut readyCut(Team t, Task task) {
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(t.ws().getId()).name("root")
                .path("/").depth(0).systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(folder.getId()).workspaceId(t.ws().getId())
                .taskId(task.getId()).name("cut_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(t.editor().getId()).build());
        ReviewVersion v1 = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(t.ws().getId()).fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(t.editor().getId()).build());
        asset.setCurrentVersionId(v1.getId());
        return new Cut(assetRepository.save(asset), v1);
    }

    /** A verified {@code /r/} follower of {@code cut} (a client who entered their PIN). */
    private void follow(Team t, String email, ReviewAsset cut) {
        ShareLink staffLink = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(t.ws().getId()).createdById(t.admin().getId()).build());
        guestSubscriptionRepository.save(GuestSubscription.builder().email(email).assetId(cut.getId())
                .shareLinkId(staffLink.getId()).verifiedAt(LocalDateTime.now())
                .unsubscribeToken(UUID.randomUUID().toString()).build());
    }

    private ResultActions move(User user, Task task, String status, String via) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("status", status);
        body.put("version", reload(task).getVersion());
        body.put("via", via);
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private ResultActions guestDecision(ShareLink link, String versionId, String decision, String name, String email)
            throws Exception {
        return mockMvc.perform(post("/api/v1/review/share/" + link.getSlug() + "/decision").with(csrf())
                .header("X-Forwarded-For", ip()).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("versionId", versionId, "decision", decision, "guestName", name,
                        "guestEmail", email))));
    }

    /** The editor's row of the admin Salary page of the period. */
    private JsonNode payrollRow(Team t, User editor, String periodId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/workspaces/" + t.ws().getId() + "/payroll/periods/" + periodId)
                        .header("Authorization", bearer(t.admin())))
                .andExpect(status().isOk())
                .andReturn();
        for (JsonNode row : objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("editors")) {
            if (editor.getId().equals(row.path("userId").asString())) {
                return row;
            }
        }
        throw new AssertionError("no payroll row for the editor");
    }

    private static void assertAmount(BigDecimal expected, JsonNode node) {
        assertNotNull(node, "missing amount");
        assertEquals(0, expected.compareTo(node.decimalValue()), expected + " vs " + node);
    }

    // ------------------------------------------------------------------------------------------------ upload + Mux

    /** Task upload: initiate → PUT to the fake R2 → complete → PROCESSING with a Mux asset id. */
    private String uploadTaskVideoUntilProcessing(User editor, Workspace workspace, Task task, String fileName)
            throws Exception {
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/task-upload/initiate").with(csrf())
                        .header("Authorization", bearer(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("workspaceId", workspace.getId(), "taskId", task.getId(),
                                "fileName", fileName, "mimeType", "video/mp4", "sizeBytes", (long) mp4Bytes().length))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();
        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), mp4Bytes(), "video/mp4");
        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete").with(csrf())
                        .header("Authorization", bearer(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("PROCESSING"));
        awaitUntil("versionId=" + versionId + " has its Mux asset",
                () -> versionRepository.findById(versionId).map(v -> v.getMuxAssetId() != null).orElse(false));
        return versionId;
    }

    /** A signed Mux "ready" webhook to the real endpoint. Returns the webhook event id. */
    private String sendReady(String versionId) throws Exception {
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        String eventId = "evt_" + UUID.randomUUID();
        postWebhook(objectMapper.writeValueAsString(fakeMuxService.readyWebhookPayload(eventId, muxAssetId)));
        return eventId;
    }

    /** A signed Mux "errored" webhook to the real endpoint. */
    private void sendErrored(String versionId, String reason) throws Exception {
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        postWebhook(objectMapper.writeValueAsString(
                fakeMuxService.erroredWebhookPayload("evt_" + UUID.randomUUID(), muxAssetId, reason)));
    }

    private void postWebhook(String body) throws Exception {
        mockMvc.perform(post("/api/v1/webhooks/mux")
                        .header("Mux-Signature", signatureVerifier.sign(body, Instant.now().getEpochSecond()))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    /** The durable listener of that version's ReviewVersionReadyEvent has finished (also when it decided to do nothing). */
    private void awaitReadyEventHandled(String versionId) {
        awaitUntil("ReviewVersionReadyEvent of " + versionId + " completed", () -> {
            Integer n = jdbcTemplate.queryForObject("SELECT count(*) FROM event_publication WHERE event_type LIKE ? "
                    + "AND serialized_event LIKE ? AND completion_date IS NOT NULL", Integer.class,
                    "%ReviewVersionReadyEvent", "%" + versionId + "%");
            return n != null && n >= 1;
        });
    }

    private static byte[] mp4Bytes() {
        byte[] head = new byte[64];
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, head, 4, 4);
        System.arraycopy("isom".getBytes(StandardCharsets.US_ASCII), 0, head, 8, 4);
        return head;
    }

    // ------------------------------------------------------------------------------------------------ reading back

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private TaskStatusHistory lastRow(Task task) {
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertFalse(rows.isEmpty(), "no history row");
        return rows.get(rows.size() - 1);
    }

    private List<Notification> titled(User user, String title) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && title.equals(n.getTitle()))
                .toList();
    }

    private List<Notification> ofType(User user, NotificationType type) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && n.getType() == type)
                .toList();
    }

    private List<Notification> rowsAbout(User user, Task task) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && task.getId().equals(n.getTaskId())
                        && n.getType() != NotificationType.TASK_ASSIGNED)
                .toList();
    }

    private List<ClientMessageDelivery> deliveries(Task task) {
        return deliveryRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(task.getWorkspaceId(), task.getId());
    }

    /** Client messages go after commit, off the request thread: wait (bounded) for them to settle, then a little more. */
    private List<ClientMessageDelivery> settled(Task task, ClientMessageKind kind, int expected) throws InterruptedException {
        long until = System.currentTimeMillis() + 15_000;
        List<ClientMessageDelivery> rows = deliveries(task).stream().filter(d -> d.getKind() == kind).toList();
        while (System.currentTimeMillis() < until
                && (rows.size() < expected || rows.stream().anyMatch(d -> d.getStatus() == ClientDeliveryStatus.PENDING))) {
            Thread.sleep(100);
            rows = deliveries(task).stream().filter(d -> d.getKind() == kind).toList();
        }
        Thread.sleep(400);
        return deliveries(task).stream().filter(d -> d.getKind() == kind).toList();
    }

    private static Set<String> keys(List<ClientMessageDelivery> rows) {
        return rows.stream().map(d -> d.getChannel() + "|" + d.getRecipientKey()).collect(Collectors.toSet());
    }

    // ------------------------------------------------------------------------------------------------ small things

    private void awaitUntil(String what, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Not within 15s: " + what);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /** Deadlines are Vietnam wall time (TaskDeadlines.now), whatever the container's zone. */
    private static LocalDateTime vietnamNow() {
        return LocalDateTime.now(VIETNAM);
    }

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private void member(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role)
                .build());
    }

    private static String ip() {
        return "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }
}
