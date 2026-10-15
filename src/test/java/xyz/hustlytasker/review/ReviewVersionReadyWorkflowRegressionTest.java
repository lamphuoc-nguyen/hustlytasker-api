package xyz.hustlytasker.review;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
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
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.media.MuxSignatureVerifier;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Outcome;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SwitchCode;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Video-review R6 (spec §5.4 invariants, D10 / acceptance F "New version không tự đổi trạng thái…"): the new upload
 * paths of R6 change NOTHING about what a ready cut does to its task.
 *
 * <p>For every starting status × the C1/T3 switches, the same task situation is run twice through the real path
 * ({@code task-upload/initiate} → R2 → {@code complete} → signed Mux webhook → durable listener):
 * <ol>
 *   <li><b>before R6</b> — the task's first cut, no explicit target (the only C2 shape that existed);</li>
 *   <li><b>R6</b> — the review page's "New version": C2 naming the task's own asset by {@code assetId}, with a
 *       different file name.</li>
 * </ol>
 * Both must land exactly where {@code TaskSyncServiceImpl.syncTaskOnVersionReady} put a ready cut before R6 (the table
 * pinned below, the same one {@code ReviewTaskSyncOnReadyIntegrationTest} covers case by case), with the same one
 * history row — and neither may submit, approve or send anything to the client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewVersionReadyWorkflowRegressionTest {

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
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private FakeMuxService fakeMuxService;
    @Autowired private MuxSignatureVerifier signatureVerifier;

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
        fakeMuxService.reset();
    }

    /** What a ready cut did to its task before R6 — status after, and the one history row it wrote. */
    record Expected(String to, Outcome outcome, SwitchCode switchCode, SkipReason skipReason) {
    }

    record Case(String from, boolean c1, boolean t3, Expected expected) {
        @Override
        public String toString() {
            return from + " C1=" + (c1 ? "on" : "off") + " T3=" + (t3 ? "on" : "off");
        }
    }

    static Stream<Case> table() {
        String inProgress = TaskStatusCatalog.IN_PROGRESS;
        String assigned = TaskStatusCatalog.ASSIGNED;
        String overdue = TaskStatusCatalog.OVERDUE;
        String a2 = TaskStatusCatalog.REVIEW_A2;
        String a3 = TaskStatusCatalog.REVIEW_A3;
        String a4 = TaskStatusCatalog.REVIEW_A4;
        String done = TaskStatusCatalog.COMPLETED;
        return Stream.of(
                // C1 on, T3 off — V1 / E1 / E1b / A2 stays / fix round waits / closed never moves.
                new Case(inProgress, true, false, new Expected(a2, Outcome.CHANGED, SwitchCode.C1, null)),
                new Case(assigned, true, false, new Expected(overdue, Outcome.CHANGED, SwitchCode.C1, null)),
                new Case(overdue, true, false, new Expected(overdue, Outcome.SKIPPED, SwitchCode.C1, SkipReason.ALREADY_IN_STATE)),
                new Case(a2, true, false, new Expected(a2, Outcome.SKIPPED, SwitchCode.C1, SkipReason.ALREADY_IN_STATE)),
                new Case(a3, true, false, new Expected(a3, Outcome.SKIPPED, SwitchCode.T3, SkipReason.SWITCH_OFF)),
                new Case(a4, true, false, new Expected(a2, Outcome.CHANGED, SwitchCode.C1, null)),
                new Case(done, true, false, new Expected(done, Outcome.SKIPPED, SwitchCode.C1, SkipReason.TASK_CLOSED)),
                // C1 off, T3 off — nothing moves, the row says why.
                new Case(inProgress, false, false, new Expected(inProgress, Outcome.SKIPPED, SwitchCode.C1, SkipReason.SWITCH_OFF)),
                new Case(assigned, false, false, new Expected(assigned, Outcome.SKIPPED, SwitchCode.C1, SkipReason.SWITCH_OFF)),
                new Case(a4, false, false, new Expected(a4, Outcome.SKIPPED, SwitchCode.C1, SkipReason.SWITCH_OFF)),
                new Case(a3, false, false, new Expected(a3, Outcome.SKIPPED, SwitchCode.T3, SkipReason.SWITCH_OFF)),
                // T3 on — the revised cut is submitted for the assignee (A3 → A4); T3 changes nothing else.
                new Case(a3, true, true, new Expected(a4, Outcome.CHANGED, SwitchCode.T3, null)),
                new Case(a3, false, true, new Expected(a4, Outcome.CHANGED, SwitchCode.T3, null)),
                new Case(inProgress, true, true, new Expected(a2, Outcome.CHANGED, SwitchCode.C1, null)),
                new Case(inProgress, false, true, new Expected(inProgress, Outcome.SKIPPED, SwitchCode.C1, SkipReason.SWITCH_OFF)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("table")
    void aReadyCutDoesToTheTaskExactlyWhatItDidBeforeR6(Case c) throws Exception {
        Workspace workspace = newWorkspace(c.c1(), c.t3());
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        // Before R6: the task's first cut, no explicit target.
        Task legacy = newTask(workspace, editor, manager, c.from());
        String legacyVersion = uploadUntilProcessing(editor, workspace, legacy, "cut.mp4", null);
        sendReady(legacyVersion);
        awaitReadyEventHandled(legacyVersion);

        // R6: "New version" on the review page — the task's own asset named, a different file name.
        Task viaNewVersion = newTask(workspace, editor, manager, c.from());
        ReviewAsset existing = seedReadyFirstCut(workspace, viaNewVersion, editor);
        String newVersion = uploadUntilProcessing(editor, workspace, viaNewVersion, "cut FINAL v2.mp4", existing.getId());
        assertEquals(existing.getId(), versionRepository.findById(newVersion).orElseThrow().getAssetId(),
                "the explicit New version landed on the task's own asset");
        sendReady(newVersion);
        awaitReadyEventHandled(newVersion);

        Outcome legacyOutcome = assertTaskLandedAsBefore(legacy, legacyVersion, c);
        Outcome newOutcome = assertTaskLandedAsBefore(viaNewVersion, newVersion, c);
        assertEquals(legacyOutcome, newOutcome, "both upload paths behave identically");
    }

    private Outcome assertTaskLandedAsBefore(Task task, String versionId, Case c) {
        Task after = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(c.expected().to(), after.getStatus(), c + ": status after the ready cut");

        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size(), c + ": exactly one history row per ready cut");
        TaskStatusHistory row = history.get(0);
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, row.getTrigger(), "only the pipeline moved it — no submit");
        assertEquals(c.expected().outcome(), row.getOutcome(), c + ": outcome");
        assertEquals(c.expected().switchCode(), row.getSwitchCode(), c + ": switch");
        assertEquals(c.expected().skipReason(), row.getSkipReason(), c + ": skip reason");
        assertEquals(c.from(), row.getFromStatus());
        assertEquals(versionId, row.getVersionId());

        // Upload / new version never approve or send: no client mark, no client link, no review link of any kind.
        assertNull(after.getClientReview(), "nothing was sent to the client");
        assertTrue(shareLinkRepository.findAll().stream().noneMatch(s -> task.getId().equals(s.getTaskId())),
                "no share link was minted");
        return row.getOutcome();
    }

    // ================================================================================ Storage uploads (wave-1 review)

    /**
     * R6 sends Storage uploads straight into the open folder with intent NEW_ASSET. Into a task folder that must stay what
     * the pre-R6 "upload to root, then move" flow made: a library file, not the task's newest output, and its READY moves
     * nothing (no status change, no history row, no client-link revoke).
     */
    @org.junit.jupiter.api.Test
    void aStorageUploadIntoATaskFolderIsALibraryFileAndItsReadyNeverMovesTheTask() throws Exception {
        Workspace workspace = newWorkspace(true, true);
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Client brand = newClient(workspace);
        Task task = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, brand);
        ReviewFolder taskFolder = taskFolderUnderProject(workspace, brand, task);

        String versionId = uploadToStorageUntilProcessing(manager, workspace, taskFolder.getId(), "drop.mp4");
        ReviewAsset dropped = assetRepository.findById(versionRepository.findById(versionId).orElseThrow().getAssetId())
                .orElseThrow();
        assertEquals(taskFolder.getId(), dropped.getFolderId(), "filed in the folder it was dropped on");
        assertNull(dropped.getTaskId(), "not linked to the task");
        sendReady(versionId);
        awaitReadyEventHandled(versionId);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, taskRepository.findById(task.getId()).orElseThrow().getStatus());
        assertTrue(taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).isEmpty(),
                "a Storage upload writes no task history");
    }

    /** An editor may not file into a colleague's task folder, even when it sits under a project they work on. */
    @org.junit.jupiter.api.Test
    void anEditorCannotUploadIntoAColleaguesTaskFolder() throws Exception {
        Workspace workspace = newWorkspace(true, false);
        User manager = newUser("manager");
        addMember(workspace, manager, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        User colleague = newUser("colleague");
        addMember(workspace, colleague, WorkspaceRole.MEMBER);
        Client brand = newClient(workspace);
        Task editorsTask = newTask(workspace, editor, manager, TaskStatusCatalog.IN_PROGRESS, brand);
        newTask(workspace, colleague, manager, TaskStatusCatalog.IN_PROGRESS, brand);
        ReviewFolder editorsTaskFolder = taskFolderUnderProject(workspace, brand, editorsTask);

        for (boolean withIntent : new boolean[]{true, false}) {
            Map<String, Object> body = storageBody(workspace, editorsTaskFolder.getId(), "sneak.mp4", withIntent);
            mockMvc.perform(post("/api/v1/review/uploads/initiate")
                            .with(csrf())
                            .header("Authorization", bearerFor(colleague))
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(body)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(1314));
        }
        assertTrue(assetRepository.findAll().stream().noneMatch(a -> editorsTaskFolder.getId().equals(a.getFolderId())),
                "nothing was filed into the colleague's task folder");
        // The project folder itself stays open to them (their own project).
        String own = uploadToStorageUntilProcessing(colleague, workspace, editorsTaskFolder.getParentId(), "mine.mp4");
        assertNull(assetRepository.findById(versionRepository.findById(own).orElseThrow().getAssetId()).orElseThrow()
                .getTaskId());
    }

    private Client newClient(Workspace workspace) {
        return clientRepository.save(Client.builder().name("Brand_" + UUID.randomUUID()).profileId(workspace.getProfileId())
                .status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task newTask(Workspace workspace, User assignee, User assignedBy, String status, Client client) {
        Task task = newTask(workspace, assignee, assignedBy, status);
        task.setClientId(client.getId());
        return taskRepository.save(task);
    }

    /** /{brand} (tagged with the project) then /{brand}/{taskId} (tagged with the task), as the explorer lays them out. */
    private ReviewFolder taskFolderUnderProject(Workspace workspace, Client brand, Task task) {
        ReviewFolder project = folderRepository.save(ReviewFolder.builder().workspaceId(workspace.getId())
                .name(brand.getName()).path("/" + brand.getName()).depth(1).clientId(String.valueOf(brand.getId()))
                .build());
        return folderRepository.save(ReviewFolder.builder().workspaceId(workspace.getId()).parentId(project.getId())
                .name(task.getId()).path("/" + brand.getName() + "/" + task.getId()).depth(2).taskId(task.getId())
                .build());
    }

    private Map<String, Object> storageBody(Workspace workspace, String folderId, String fileName, boolean withIntent) {
        Map<String, Object> body = new HashMap<>(Map.of(
                "workspaceId", workspace.getId(),
                "folderId", folderId,
                "fileName", fileName,
                "mimeType", "video/mp4",
                "sizeBytes", (long) mp4Bytes().length));
        if (withIntent) {
            body.put("intent", "NEW_ASSET");
        }
        return body;
    }

    /** Storage's R6 upload (C1, folder + NEW_ASSET), PUT R2, complete, PROCESSING with a Mux asset id. */
    private String uploadToStorageUntilProcessing(User user, Workspace workspace, String folderId, String fileName)
            throws Exception {
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(storageBody(workspace, folderId, fileName, true))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();
        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), mp4Bytes(), "video/mp4");
        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("PROCESSING"));
        awaitUntil("versionId=" + versionId + " has a muxAssetId",
                () -> versionRepository.findById(versionId).map(v -> v.getMuxAssetId() != null).orElse(false));
        return versionId;
    }

    // ================================================================================ fixtures

    /** A first cut already READY on the task (written directly — its own READY would have run the table already). */
    private ReviewAsset seedReadyFirstCut(Workspace workspace, Task task, User editor) {
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(workspace.getId())
                .name("root")
                .path("/")
                .depth(0)
                .systemKey("root:" + UUID.randomUUID())
                .taskId(task.getId())
                .build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId())
                .workspaceId(workspace.getId())
                .taskId(task.getId())
                .name("cut.mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .createdById(editor.getId())
                .build());
        ReviewVersion v1 = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(1)
                .workspaceId(workspace.getId())
                .fileName("cut.mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes(64L)
                .durationMs(2_000)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(editor.getId())
                .build());
        ReviewAsset fresh = assetRepository.findById(asset.getId()).orElseThrow();
        fresh.setCurrentVersionId(v1.getId());
        return assetRepository.save(fresh);
    }

    private Workspace newWorkspace(boolean c1, boolean t3) {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        AutomationSwitchesFixture.save(workspaceSettingsRepository, workspace.getId(), s -> {
            s.setMoveToReviewWhenReady(c1);
            s.setAutoSubmitRevisedVersions(t3);
        });
        return workspace;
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

    private void addMember(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** initiate (C2, optionally naming the task's asset) → PUT R2 → complete → PROCESSING with a Mux asset id. */
    private String uploadUntilProcessing(User editor, Workspace workspace, Task task, String fileName, String assetId)
            throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of(
                "workspaceId", workspace.getId(),
                "taskId", task.getId(),
                "fileName", fileName,
                "mimeType", "video/mp4",
                "sizeBytes", (long) mp4Bytes().length));
        if (assetId != null) {
            body.put("assetId", assetId);
        }
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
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

    /** The ReviewVersionReadyEvent listener for this version has finished (also when it decided to do nothing). */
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
        throw new AssertionError("Still not true after 15 s: " + what);
    }

    private static byte[] mp4Bytes() {
        byte[] head = new byte[64];
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, head, 4, 4);
        System.arraycopy("isom".getBytes(StandardCharsets.US_ASCII), 0, head, 8, 4);
        return head;
    }
}
