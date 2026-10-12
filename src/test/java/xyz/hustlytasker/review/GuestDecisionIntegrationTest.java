package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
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
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.GuestDecision;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.GuestDecisionRecordedEvent;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.GuestDecisionBackupService;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F08 Giai đoạn C: C1 (comment khách), C2 (assertVersionInShare), C3-C5 (lõi quyết định), C6/C7
 * (đồng bộ Task), C10 (listener backup). Cùng khuôn MockMvc/Testcontainers với
 * {@code GuestShareIntegrationTest}, và cũng không có một dòng JWT nào — mọi request ở đây là khách
 * ẩn danh.
 *
 * <p><b>Mỗi test dùng một IP riêng</b> ({@link #guestIp()} qua header {@code X-Forwarded-For}, được
 * {@code IpUtil} tin vì {@code MockMvc} gửi từ loopback). Không phải để "test IP" — mà vì cả ba
 * limiter của Giai đoạn C đều key theo IP, và mọi test trong file dùng chung một Redis: để chung
 * một IP thì test thứ sáu trở đi sẽ đỏ vì 429, không liên quan gì tới thứ nó định kiểm. Cùng họ với
 * bài học F08-13 ({@code findAll()} không bao giờ là phạm vi đúng khi container dùng chung) —
 * trạng thái toàn cục dùng chung phải được cô lập theo khoá của fixture, dù trạng thái đó nằm ở
 * Postgres hay ở Redis.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class GuestDecisionIntegrationTest {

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
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ReviewActivityRepository activityRepository;
    @Autowired private GuestDecisionBackupService backupService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private NotificationRepository notificationRepository;

    private static final String BASE = "/api/v1/review/share/";

    // ---- fixtures ------------------------------------------------------------------------------

    /** Một IP riêng cho mỗi test — xem javadoc class. */
    private static String guestIp() {
        return "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }

    /** C1-C3 on: V5 (Request changes moves A5 to A6) runs under C2, off by default since V70 (owner decision 2026-10-04). */
    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        AutomationSwitchesFixture.coreOn(workspaceSettingsRepository, workspace.getId());
        return workspace;
    }

    private User newUser() {
        String username = "u_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private Task newTask(Workspace workspace, User assignee, String status) {
        return taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID())
                .status(status)
                .workspaceId(workspace.getId())
                .assigneeId(assignee == null ? null : assignee.getId())
                .value(BigDecimal.ZERO)
                .build());
    }

    private ShareLink newShareLink(Workspace workspace, User creator, boolean showAllVersions, boolean allowComments) {
        return shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(workspace.getId()).createdById(creator.getId())
                .allowComments(allowComments).allowDownload(false).downloadOnlyWhenApproved(true)
                .showAllVersions(showAllVersions)
                .build());
    }

    private ReviewVersion newVersion(Workspace ws, ReviewAsset asset, User uploader, int number,
                                     ReviewPipelineStatus pipeline, ReviewState state) {
        return versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(number).workspaceId(ws.getId())
                .fileName("v" + number + ".mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(pipeline).reviewState(state)
                .uploaderId(uploader.getId()).build());
    }

    /**
     * Một cảnh đầy đủ: workspace + task + folder + asset (đã trỏ HEAD) + share link + dòng
     * {@code ShareLinkItem} nối asset vào board.
     */
    private record Scene(Workspace workspace, User staff, Task task, ReviewAsset asset,
                         ReviewVersion head, ShareLink share) {
    }

    private Scene newScene(String taskStatus, boolean showAllVersions, boolean allowComments) {
        Workspace ws = newWorkspace();
        User staff = newUser();
        Task task = newTask(ws, staff, taskStatus);
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(ws.getId()).name("root").path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.getId()).taskId(task.getId())
                .name("asset_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(staff.getId()).build());
        ReviewVersion head = newVersion(ws, asset, staff, 1,
                ReviewPipelineStatus.READY, ReviewState.AWAITING_REVIEW);
        asset.setCurrentVersionId(head.getId());
        asset = assetRepository.save(asset);

        ShareLink share = newShareLink(ws, staff, showAllVersions, allowComments);
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), asset.getId());
        return new Scene(ws, staff, task, asset, head, share);
    }

    // ---- request helpers -----------------------------------------------------------------------

    private MockHttpServletRequestBuilder decision(Scene scene, String ip, GuestDecision decision,
                                                   String versionId, String note) throws Exception {
        var body = new java.util.HashMap<String, Object>();
        body.put("versionId", versionId);
        body.put("decision", decision.name());
        if (note != null) {
            body.put("note", note);
        }
        // Danh tính inline (§5.6(a)) thay vì gọi POST /identity trước — chính nhánh mà bản tóm tắt
        // đầu tiên của checklist bỏ sót, nên nó được dùng làm đường mặc định của mọi test ở đây.
        body.put("guestName", "Khách Test");
        body.put("guestEmail", "khach-" + UUID.randomUUID() + "@example.com");
        return post(BASE + scene.share().getSlug() + "/decision")
                .with(csrf())
                .header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
    }

    private ReviewVersion reload(ReviewVersion version) {
        return versionRepository.findById(version.getId()).orElseThrow();
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private ReviewAsset reload(ReviewAsset asset) {
        return assetRepository.findById(asset.getId()).orElseThrow();
    }

    // ================================================================================ C3/C4/C7

    @Test
    void approveOnHeadFlipsVersionStampsAssetAndSettlesClientReview() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewState").value("APPROVED"))
                .andExpect(jsonPath("$.data.changed").value(true))
                .andExpect(jsonPath("$.data.head").value(true));

        assertEquals(ReviewState.APPROVED, reload(scene.head()).getReviewState());
        assertEquals(TaskStatusCatalog.COMPLETED, reload(scene.asset()).getStatusId());

        Task task = reload(scene.task());
        assertEquals("APPROVED", task.getClientReview());
        // C7: KHÔNG đụng Task.status — "Hoàn tất" là quyết định của quản lý, không phải hệ quả tự
        // động của một cú bấm từ khách (xem javadoc TaskSyncService.settleTaskOnGuestApproved).
        assertEquals(TaskStatusCatalog.REVIEW_A5, task.getStatus());
        // §14 / W1-A 2e (W1 fix — was "no history row"): the approval is on the record like the portal's, as a skip — the
        // task stays at A5 for an admin — by the client's typed name, with the cut and version it was given on.
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        TaskStatusHistory row = history.get(0);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, row.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.ALREADY_IN_STATE, row.getSkipReason());
        assertEquals(TaskStatusHistory.Trigger.CLIENT_APPROVE, row.getTrigger());
        assertNull(row.getSwitchCode(), "V8 is no automation");
        assertEquals(TaskStatusHistory.ActorType.CLIENT, row.getActorType());
        assertEquals("Khách Test", row.getActorName());
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.getToStatus());
        assertEquals(scene.asset().getId(), row.getAssetId());
        assertEquals(scene.head().getId(), row.getVersionId());
    }

    // ================================================================================ C6 + A10

    @Test
    void requestChangesOnHeadMovesA5ToA6AndWritesGuestSourcedHistory() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewState").value("CHANGES_REQUESTED"));

        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVIEW_A6, task.getStatus());
        assertEquals("CHANGES", task.getClientReview());

        // A10 (người dùng chốt 2026-08-26): đây là dòng TaskStatusHistory đầu tiên trong hệ mang
        // nguồn GUEST — cột changedByGuestSessionId có từ F07 và tới giờ chưa có ai ghi.
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        assertEquals(TaskStatusHistory.Source.GUEST, history.get(0).getSource());
        assertEquals(TaskStatusCatalog.REVIEW_A5, history.get(0).getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A6, history.get(0).getToStatus());
        assertNull(history.get(0).getChangedByUserId());
        assertNotNull(history.get(0).getChangedByGuestSessionId(),
                "không có dòng này thì saveAndFlush ở flipStatusForGuest đã bị clear() nuốt mất");
        // Spec v2 §14: the client, by the name and email they typed — a snapshot that outlives their guest session.
        assertEquals(TaskStatusHistory.ActorType.CLIENT, history.get(0).getActorType());
        assertEquals(TaskStatusHistory.Trigger.CLIENT_REQUEST_CHANGES, history.get(0).getTrigger());
        assertEquals(TaskStatusHistory.SwitchCode.C2, history.get(0).getSwitchCode());
        assertEquals("Khách Test", history.get(0).getActorName());
        assertTrue(history.get(0).getActorEmail().endsWith("@example.com"));
        // §14 "Video, bản liên quan": the cut and the head version the client asked changes on.
        assertEquals(scene.asset().getId(), history.get(0).getAssetId());
        assertEquals(scene.head().getId(), history.get(0).getVersionId());
        assertEquals(scene.head().getVersionNumber(), history.get(0).getVersionNumber());
    }

    /**
     * §5.6(b), nửa còn lại của luật C6 — và là nửa mà cách đọc nghĩa đen của sequence F08 sẽ làm
     * SAI: task đang ở A6 (khách đã phản hồi rồi) mà khách bấm request-changes lần nữa thì KHÔNG bị
     * kéo về {@code Revision}. State diagram F07 không có cạnh nào như vậy.
     */
    @Test
    void requestChangesDoesNotDragAnA6TaskBackToRevision() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A6, false, true);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());

        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVIEW_A6, task.getStatus());
        assertEquals("CHANGES", task.getClientReview(), "status không lật nhưng clientReview vẫn đóng dấu (msg#51)");
        // Spec v2 §14 / AC53 (replaces "no row"): V5 looked and did not move — one skip row, the client named.
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, history.get(0).getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.ALREADY_IN_STATE, history.get(0).getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C2, history.get(0).getSwitchCode());
        assertEquals(TaskStatusHistory.ActorType.CLIENT, history.get(0).getActorType());
        assertEquals("Khách Test", history.get(0).getActorName());
    }

    /**
     * Cạnh fallback DUY NHẤT mà state diagram F07 vẽ: {@code Đang thực hiện → Revision}, giữ deadline. Spec v2 §9.3 (W1
     * fix): only for a task that was sent — the manager pulled it back to Đang thực hiện while the link stayed live, so it
     * still carries the mark ({@code AWAITING}); the unsent case is {@code requestChangesOnATaskNeverSent...}.
     */
    @Test
    void requestChangesFallsBackToRevisionFromInProgressAndKeepsTheDeadline() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.IN_PROGRESS, false, true);
        LocalDateTime deadline = LocalDateTime.now().plusDays(3).withNano(0);
        Task withDeadline = reload(scene.task());
        withDeadline.setDeadline(deadline);
        withDeadline.setClientReview("AWAITING");
        taskRepository.save(withDeadline);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());

        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVISION, task.getStatus());
        // "giữ deadline" — nhãn của chính cạnh đó. Lệch có chủ ý khỏi requiresNullDeadline(REVISION)
        // mà D1 của F04 áp cho đường NHÂN VIÊN; xem comment trong syncTaskOnGuestChangesRequested.
        assertEquals(deadline, task.getDeadline());
    }

    /** §4 luật cuối: một sự kiện review không bao giờ lật một task đã kết thúc vòng đời. */
    @Test
    void aDecisionOnATerminalTaskLeavesTheTaskAloneButStillFlipsTheVersion() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.COMPLETED, false, true);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());

        assertEquals(ReviewState.CHANGES_REQUESTED, reload(scene.head()).getReviewState());
        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.COMPLETED, task.getStatus());
        assertNull(task.getClientReview(), "guard terminal nằm trong WHERE của settleGuestClientReview");
        // AC17 / R1: the decision is on the record as a skip — status and pay untouched.
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        assertEquals(TaskStatusHistory.SkipReason.TASK_CLOSED, history.get(0).getSkipReason());
    }

    // ================================================================================ C4 (non-head)

    /**
     * {@code opt [isHead]} — bản CŨ chỉ lật state của chính nó. Cần {@code showAllVersions=true},
     * nếu không {@code GuestShareVersionResolver} đã chặn từ trước (test ngay dưới).
     */
    @Test
    void aDecisionOnAnOlderVersionFlipsOnlyThatVersion() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, true, true);
        ReviewVersion older = newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.READY, ReviewState.AWAITING_REVIEW);
        // scene.head() vẫn là currentVersionId; `older` là một bản khác KHÔNG phải head.

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, older.getId(), null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.head").value(false));

        assertEquals(ReviewState.APPROVED, reload(older).getReviewState());
        assertEquals(ReviewState.AWAITING_REVIEW, reload(scene.head()).getReviewState());
        assertNull(reload(scene.asset()).getStatusId(), "bản cũ không được đóng dấu lên asset");
        assertNull(reload(scene.task()).getClientReview(), "bản cũ không được đụng tới Task");
    }

    @Test
    void anOlderVersionIsInvisibleWhenTheLinkDoesNotShowAllVersions() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        ReviewVersion older = newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.READY, ReviewState.AWAITING_REVIEW);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, older.getId(), null))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1164));
    }

    @Test
    void aVersionOfAnotherShareIsNotFound() throws Exception {
        Scene a = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        Scene b = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        mockMvc.perform(decision(a, guestIp(), GuestDecision.APPROVE, b.head().getId(), null))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1164));
    }

    // ================================================================================ C3 guards

    @Test
    void aDecisionOnADraftVersionIsRejected() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        ReviewVersion draft = reload(scene.head());
        draft.setReviewState(ReviewState.DRAFT);
        versionRepository.save(draft);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, draft.getId(), null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1165));
    }

    @Test
    void aDecisionOnAVersionStillProcessingIsRejected() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        ReviewVersion processing = reload(scene.head());
        processing.setPipelineStatus(ReviewPipelineStatus.PROCESSING);
        versionRepository.save(processing);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, processing.getId(), null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1165));
    }

    // ================================================================================ C3 no-op + C5

    /**
     * msg#46 — bất biến số 1 của cả cụm: bấm lại đúng quyết định đang có là 200, {@code changed=false},
     * ghi chú VẪN được lưu, và KHÔNG có dòng {@code ReviewActivity} thứ hai.
     */
    @Test
    void repeatingTheSameDecisionIsA200NoopThatStillSavesTheNote() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, GuestDecision.APPROVE, scene.head().getId(), "lần một"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.changed").value(true));

        mockMvc.perform(decision(scene, ip, GuestDecision.APPROVE, scene.head().getId(), "lần hai"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.changed").value(false))
                .andExpect(jsonPath("$.data.reviewState").value("APPROVED"));

        List<ReviewComment> notes = commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(scene.head().getId());
        assertEquals(2, notes.size(), "ghi chú của lần bấm no-op vẫn phải được lưu");
        assertEquals("lần một", notes.get(0).getBody());
        assertEquals("lần hai", notes.get(1).getBody());

        assertEquals(1, activityRepository.findByWorkspaceIdAndVersionIdOrderByCreatedAtAsc(scene.workspace().getId(), scene.head().getId()).size(),
                "no-op không phải một cú lật, nên không sinh dòng activity");
    }

    /** §4 luật 4: "mới nhất thắng", và MỖI cú lật ghi một dòng. */
    @Test
    void flippingBackAndForthWritesOneActivityRowPerFlip() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());
        mockMvc.perform(decision(scene, ip, GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());
        mockMvc.perform(decision(scene, ip, GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());

        assertEquals(3, activityRepository.findByWorkspaceIdAndVersionIdOrderByCreatedAtAsc(scene.workspace().getId(), scene.head().getId()).size());
        assertEquals(ReviewState.APPROVED, reload(scene.head()).getReviewState());
        // Đóng dấu → gỡ dấu → đóng lại. Nếu applyHeadAssetStatus chỉ biết đóng mà không biết gỡ thì
        // asset sẽ mang "Hoàn tất" suốt cả quãng CHANGES_REQUESTED ở giữa.
        assertEquals(TaskStatusCatalog.COMPLETED, reload(scene.asset()).getStatusId());
    }

    @Test
    void changingTheMindBackToRequestChangesClearsTheApprovedStampOnTheAsset() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.COMPLETED, reload(scene.asset()).getStatusId());

        mockMvc.perform(decision(scene, ip, GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());
        assertNull(reload(scene.asset()).getStatusId());
    }

    /** msg#48: link tắt bình luận thì ghi chú kèm quyết định vẫn LƯU, chỉ chuyển thành internal. */
    @Test
    void theDecisionNoteBecomesInternalWhenTheLinkDisallowsComments() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, false);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, scene.head().getId(), "kín"))
                .andExpect(status().isOk());

        assertTrue(commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(scene.head().getId()).isEmpty());
        List<ReviewComment> internal = commentRepository
                .findByVersionIdAndInternalTrueAndDeletedAtIsNullOrderByCreatedAtDesc(scene.head().getId());
        assertEquals(1, internal.size());
        assertEquals("kín", internal.get(0).getBody());
        assertNotNull(internal.get(0).getGuestSessionId());
        assertNull(internal.get(0).getAuthorId(), "comment_author_xor: đúng một trong hai");
    }

    // ================================================================================ C1 comment

    @Test
    void aGuestCommentIsPublicCarriesGuestIdentityAndBumpsTheCount() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        mockMvc.perform(post(BASE + scene.share().getSlug() + "/comments")
                        .with(csrf())
                        .header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", scene.head().getId(),
                                "body", "phút 3 bị lệch tiếng",
                                "timecodeMs", 180000,
                                "guestName", "Khách A",
                                "guestEmail", "a@example.com"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.internal").value(false))
                .andExpect(jsonPath("$.data.guestName").value("Khách A"))
                .andExpect(jsonPath("$.data.authorId").doesNotExist());

        assertEquals(1, reload(scene.head()).getCommentCount());
        ReviewComment comment = commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(scene.head().getId()).get(0);
        assertEquals(scene.share().getId(), comment.getShareLinkId());
        assertNotNull(comment.getGuestSessionId());
    }

    @Test
    void aGuestCommentIsRejectedWhenTheLinkDisallowsComments() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, false);

        mockMvc.perform(post(BASE + scene.share().getSlug() + "/comments")
                        .with(csrf())
                        .header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", scene.head().getId(),
                                "body", "x",
                                "guestName", "Khách A",
                                "guestEmail", "a@example.com"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1167));
    }

    /** §5.6(a): không token, không danh tính trong body ⇒ 401, KHÔNG phải 500 hay một session ẩn danh. */
    /**
     * <b>A7 namespacing, nửa còn thiếu cho tới 2026-08-26 (F08 F3).</b> Bản sinh đôi của nó cho
     * unlock token đã có test từ Giai đoạn B (`anUnlockTokenMintedForOneShareDoesNotUnlockAnother`),
     * nhưng token DANH TÍNH thì chưa test nào gửi qua HTTP thật — cả file này dùng danh tính inline.
     *
     * <p>Cái được bảo vệ: {@code findByShareLinkIdAndTokenHash} chứ không phải một lệnh kiểm tra rời
     * nào đó có thể bị quên ở một call site tương lai. Token của link A trên link B phải bị xử lý y
     * hệt "không có danh tính" — và vì request này KHÔNG kèm name/email inline, kết quả đúng là
     * {@code GUEST_IDENTITY_REQUIRED} (1163), không phải một session thứ hai được tạo lặng lẽ.
     */
    @Test
    void aGuestTokenMintedOnOneShareIsRejectedOnAnother() throws Exception {
        Scene sceneA = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        Scene sceneB = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        String ip = guestIp();

        // Danh tính thật trên link A.
        String responseA = mockMvc.perform(post(BASE + sceneA.share().getSlug() + "/identity")
                        .with(csrf()).header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Khách A", "email", "khach-a-" + UUID.randomUUID() + "@example.com"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String guestToken = objectMapper.readTree(responseA).get("data").get("guestToken").asString();

        // Cùng token đó, mang sang link B, không kèm name/email inline.
        var body = new java.util.HashMap<String, Object>();
        body.put("versionId", sceneB.head().getId());
        body.put("decision", GuestDecision.APPROVE.name());
        mockMvc.perform(post(BASE + sceneB.share().getSlug() + "/decision")
                        .with(csrf()).header("X-Forwarded-For", ip)
                        .header("X-Guest-Token", guestToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(jsonPath("$.code").value(1163));

        // Và không có gì bị đổi trên link B.
        assertEquals(ReviewState.AWAITING_REVIEW, reload(sceneB.head()).getReviewState());

        // Đối chứng: đúng token đó trên đúng link A của nó thì chạy bình thường — nếu vế này đỏ thì
        // vế trên xanh vì token hỏng, không phải vì namespacing hoạt động.
        var bodyA = new java.util.HashMap<String, Object>();
        bodyA.put("versionId", sceneA.head().getId());
        bodyA.put("decision", GuestDecision.APPROVE.name());
        mockMvc.perform(post(BASE + sceneA.share().getSlug() + "/decision")
                        .with(csrf()).header("X-Forwarded-For", ip)
                        .header("X-Guest-Token", guestToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bodyA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.changed").value(true));
    }

    @Test
    void aGuestWriteWithNoIdentityAtAllIsRejected() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        mockMvc.perform(post(BASE + scene.share().getSlug() + "/comments")
                        .with(csrf())
                        .header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", scene.head().getId(),
                                "body", "ẩn danh"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1163));
    }

    // ================================================================================ Spec v2 §9.3 / §9.5 (W1)

    private User addManager(Scene scene) {
        User manager = newUser();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(manager.getId()).workspaceId(scene.workspace().getId()).role(WorkspaceRole.ADMIN).build());
        return manager;
    }

    private List<Notification> noticesFor(User user, NotificationType type) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && n.getType() == type)
                .toList();
    }

    private void awaitUntil(String what, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Not within 10s: " + what);
    }

    /** AC10: A5 → A6, the note is a comment, editor + manager are told (with the version and a link to the task). */
    @Test
    void ac10_requestChangesTellsTheEditorAndTheManagerOnce() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        User manager = addManager(scene);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), "màu da hơi xanh"))
                .andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(scene.task()).getStatus());
        awaitUntil("manager được báo", () -> noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).size() == 1);
        Notification toManager = noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).get(0);
        assertEquals("The client requested changes to v1", toManager.getTitle());
        assertEquals(scene.task().getId(), toManager.getTaskId());
        // 11-8 (W5-A): English, says where V5 took the task; the actor is the client (no user) — nobody is excluded.
        assertTrue(toManager.getBody().endsWith("The task moved to Client requested changes."), toManager.getBody());
        assertNull(toManager.getActorId());
        assertEquals(1, noticesFor(scene.staff(), NotificationType.VIDEO_CHANGES_REQUESTED).size(), "the editor");
    }

    /**
     * 11-G2: an editor who is also an ADMIN of the workspace (so one of "the managers" when nobody assigned the task)
     * gets ONE notice for the client's decision, not one as editor and one as manager.
     */
    @Test
    void g2_anEditorWhoIsAlsoAManagerGetsOneNoticePerDecision() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(scene.staff().getId()).workspaceId(scene.workspace().getId()).role(WorkspaceRole.ADMIN).build());
        User manager = addManager(scene);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());

        awaitUntil("manager được báo", () -> noticesFor(manager, NotificationType.VIDEO_REVIEW_APPROVED).size() == 1);
        assertEquals(1, noticesFor(scene.staff(), NotificationType.VIDEO_REVIEW_APPROVED).size(),
                "editor + manager in one person: one row");
    }

    /** AC11: a second "Request changes" on A6 (the cut already CHANGES_REQUESTED) — A6 stays, the note is kept, staff told. */
    @Test
    void ac11_requestChangesAgainOnA6KeepsTheNoteAndStillTellsTheManager() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        User manager = addManager(scene);
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, GuestDecision.REQUEST_CHANGES, scene.head().getId(), "lần một"))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(scene.task()).getStatus());

        mockMvc.perform(decision(scene, ip, GuestDecision.REQUEST_CHANGES, scene.head().getId(), "thêm: nhạc to quá"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.changed").value(false));

        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(scene.task()).getStatus(), "không đổi, không lùi");
        assertEquals(2, commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(scene.head().getId()).size());
        awaitUntil("manager được báo lần hai", () -> noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).size() == 2);
        assertTrue(noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).stream()
                .anyMatch(n -> "The client added notes to v1".equals(n.getTitle())));
    }

    /**
     * AC12: a status the manager set while the link was still live (A2) → Revision, the deadline kept (R3'). The task was
     * sent, so it still carries the mark (W1 fix: §9.3 accepts only a task that was sent).
     */
    @Test
    void ac12_requestChangesOnAManagerSetStatusFallsBackToRevisionAndKeepsTheDeadline() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A2, false, true);
        LocalDateTime deadline = LocalDateTime.now().plusDays(2).withNano(0);
        Task withDeadline = reload(scene.task());
        withDeadline.setDeadline(deadline);
        withDeadline.setClientReview("AWAITING");
        taskRepository.save(withDeadline);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());

        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVISION, task.getStatus());
        assertEquals(deadline, task.getDeadline());
        assertEquals(TaskStatusHistory.SwitchCode.C2,
                taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).get(0).getSwitchCode());
    }

    /**
     * §9.3 "Chỉ chấp nhận khi" (W1 fix): a task nobody sent (A2, no client mark — e.g. a link copied by hand) is not pulled
     * into Revision and gets no client mark; the cut's own decision, the note and the staff notice still happen. Same rule
     * as the portal (PortalDerive.wasSentToClient).
     */
    @Test
    void requestChangesOnATaskNeverSentLeavesTheTaskButKeepsTheNoteAndTellsStaff() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A2, false, true);
        User manager = addManager(scene);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), "đổi nhạc"))
                .andExpect(status().isOk());

        assertEquals(ReviewState.CHANGES_REQUESTED, reload(scene.head()).getReviewState());
        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVIEW_A2, task.getStatus());
        assertNull(task.getClientReview(), "no client mark on a task that was never sent");
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        assertEquals(TaskStatusHistory.SkipReason.NOT_A_VALID_PREDECESSOR, history.get(0).getSkipReason());
        assertEquals(1, commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(scene.head().getId()).size());
        awaitUntil("manager vẫn được báo", () -> noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).size() == 1);
    }

    /**
     * §9.3 (W1 fix): a decision on a cancelled or archived task is refused before anything is written — a link left live
     * on it can no longer flip the cut or stamp its asset approved. The portal refuses the same tasks.
     */
    @Test
    void aDecisionOnACancelledOrArchivedTaskIsRefused() throws Exception {
        Scene cancelled = newScene(TaskStatusCatalog.CANCELLED, false, true);
        mockMvc.perform(decision(cancelled, guestIp(), GuestDecision.APPROVE, cancelled.head().getId(), "ok"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1165));
        assertEquals(ReviewState.AWAITING_REVIEW, reload(cancelled.head()).getReviewState());
        assertNull(reload(cancelled.asset()).getStatusId(), "the cut is not stamped approved");
        assertTrue(commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(cancelled.head().getId()).isEmpty());

        Scene archived = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        Task task = reload(archived.task());
        task.setIsArchived(true);
        taskRepository.save(task);
        mockMvc.perform(decision(archived, guestIp(), GuestDecision.REQUEST_CHANGES, archived.head().getId(), null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1165));
        assertEquals(ReviewState.AWAITING_REVIEW, reload(archived.head()).getReviewState());
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(archived.task()).getStatus());
    }

    /** §7.4 C2 off: the note is saved, staff are told, clientReview = CHANGES — the status stays (skip SWITCH_OFF). */
    @Test
    void c2Off_requestChangesKeepsTheStatusButRecordsTheClientMarkAndTellsStaff() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        User manager = addManager(scene);
        WorkspaceSettings settings = WorkspaceSettings.defaults(scene.workspace().getId());
        settings.setMoveOnClientChanges(false);
        workspaceSettingsRepository.save(settings);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), "đổi nhạc"))
                .andExpect(status().isOk());

        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVIEW_A5, task.getStatus());
        assertEquals("CHANGES", task.getClientReview());
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, history.get(0).getSkipReason());
        assertEquals(TaskStatusCatalog.REVIEW_A6, history.get(0).getToStatus());
        assertEquals(1, commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(scene.head().getId()).size());
        awaitUntil("manager vẫn được báo", () -> noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).size() == 1);
    }

    /**
     * Owner decision 2026-10-04 (V70): a workspace that never saved its settings runs with C2 off — the client's Request
     * changes keeps the note and tells staff, but the task stays at A5 with one SWITCH_OFF row naming C2.
     */
    @Test
    void v70_withNoSettingsRowRequestChangesMovesNothing() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        User manager = addManager(scene);
        workspaceSettingsRepository.deleteById(scene.workspace().getId());

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), "đổi nhạc"))
                .andExpect(status().isOk());

        Task task = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVIEW_A5, task.getStatus());
        assertEquals("CHANGES", task.getClientReview());
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, history.get(0).getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, history.get(0).getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C2, history.get(0).getSwitchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A6, history.get(0).getToStatus());
        awaitUntil("manager vẫn được báo", () -> noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).size() == 1);
        assertTrue(workspaceSettingsRepository.findById(scene.workspace().getId()).isEmpty());
    }

    /** AC14 / V8: approve keeps A5, marks the cut and the task; editor + manager are told to confirm Hoàn tất. */
    @Test
    void ac14_approveKeepsA5AndAsksTheManagerToConfirmCompletion() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        User manager = addManager(scene);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(scene.task()).getStatus());
        assertEquals("APPROVED", reload(scene.task()).getClientReview());
        awaitUntil("manager được báo", () -> noticesFor(manager, NotificationType.VIDEO_REVIEW_APPROVED).size() == 1);
        Notification notice = noticesFor(manager, NotificationType.VIDEO_REVIEW_APPROVED).get(0);
        assertEquals("The client approved v1", notice.getTitle());
        // 11-9: the approval never completes the task — the manager is asked to.
        assertTrue(notice.getBody().endsWith("Open the task to mark it Completed."), notice.getBody());
        assertEquals(1, noticesFor(scene.staff(), NotificationType.VIDEO_REVIEW_APPROVED).size(), "the editor");
    }

    /** V8 on a task that never went through "send": the mark still becomes APPROVED, the status still stays. */
    @Test
    void approveMarksTheTaskApprovedEvenIfItWasNeverSent() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A2, false, true);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(scene.task()).getStatus());
        assertEquals("APPROVED", reload(scene.task()).getClientReview());
    }

    /** AC17: Hoàn tất with a live link — the note is saved and staff told; status (and pay) untouched. */
    @Test
    void ac17_requestChangesOnACompletedTaskKeepsTheNoteAndTellsStaff() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.COMPLETED, false, true);
        User manager = addManager(scene);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), "còn lỗi chính tả"))
                .andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.COMPLETED, reload(scene.task()).getStatus());
        assertEquals(1, commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(scene.head().getId()).size());
        awaitUntil("manager được báo", () -> noticesFor(manager, NotificationType.VIDEO_CHANGES_REQUESTED).size() == 1);
    }

    /** The backup listener never pushes a task that moved on since the decision (a new round, a manager's move). */
    @Test
    void theBackupListenerLeavesATaskThatMovedOnSinceTheDecision() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        ReviewVersion head = reload(scene.head());
        head.setReviewState(ReviewState.CHANGES_REQUESTED);
        versionRepository.save(head);
        // The decision found A2 (say), the manager has since sent the cut again (A5).
        boolean changed = backupService.replay(new GuestDecisionRecordedEvent(
                scene.workspace().getId(), scene.share().getId(), scene.asset().getId(),
                scene.head().getId(), scene.task().getId(), null,
                GuestDecision.REQUEST_CHANGES, ReviewState.CHANGES_REQUESTED, true,
                "decision-" + UUID.randomUUID(), TaskStatusCatalog.REVIEW_A2));

        assertFalse(changed);
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(scene.task()).getStatus());
    }

    // ================================================================================ C10 backup

    /**
     * msg#62 {@code superseded} — rủi ro số 1 của F08 (§6). Sự kiện mang ảnh chụp một quyết định đã
     * bị vượt qua: listener PHẢI bỏ qua, vì "đồng bộ" lúc này chính là âm thầm lùi trạng thái mới về
     * trạng thái cũ.
     */
    @Test
    void theBackupListenerSkipsASupersededDecision() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());
        mockMvc.perform(decision(scene, ip, GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());

        Task afterBoth = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVIEW_A6, afterBoth.getStatus());
        assertEquals("CHANGES", afterBoth.getClientReview());

        // Sự kiện của quyết định ĐẦU (approve) đến muộn. Nếu superseded check sai, nó sẽ đóng dấu
        // clientReview=APPROVED đè lên CHANGES — đúng kịch bản "kẻ thua ghi đè kẻ thắng".
        boolean changed = backupService.replay(new GuestDecisionRecordedEvent(
                scene.workspace().getId(), scene.share().getId(), scene.asset().getId(),
                scene.head().getId(), scene.task().getId(), null,
                GuestDecision.APPROVE, ReviewState.APPROVED, true));

        assertFalse(changed);
        assertEquals("CHANGES", reload(scene.task()).getClientReview());
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(scene.task()).getStatus());
    }

    /**
     * A14 / F4 — chạy lại listener sau khi đường đồng bộ đã làm xong việc KHÔNG được đổi kết quả
     * cuối. Đây là tính chất khiến sự kiện bền được phép retry.
     */
    @Test
    void replayingTheBackupListenerIsIdempotent() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.REQUEST_CHANGES, scene.head().getId(), null))
                .andExpect(status().isOk());

        Task afterSync = reload(scene.task());
        int versionAfterSync = afterSync.getVersion();
        int historyAfterSync = taskStatusHistoryRepository
                .findByTaskIdOrderByCreatedAtAsc(scene.task().getId()).size();

        // The event exactly as the sync path published it: its decision key and the status the decision found (A5).
        String decisionKey = activityRepository.findByWorkspaceIdAndVersionIdOrderByCreatedAtAsc(
                scene.workspace().getId(), scene.head().getId()).get(0).getId();
        GuestDecisionRecordedEvent event = new GuestDecisionRecordedEvent(
                scene.workspace().getId(), scene.share().getId(), scene.asset().getId(),
                scene.head().getId(), scene.task().getId(), null,
                GuestDecision.REQUEST_CHANGES, ReviewState.CHANGES_REQUESTED, true,
                decisionKey, TaskStatusCatalog.REVIEW_A5);

        assertFalse(backupService.replay(event), "đường đồng bộ đã làm xong — backup phải là no-op");
        assertFalse(backupService.replay(event), "và lần thứ ba cũng vậy");

        Task afterReplay = reload(scene.task());
        assertEquals(TaskStatusCatalog.REVIEW_A6, afterReplay.getStatus());
        assertEquals("CHANGES", afterReplay.getClientReview());
        assertEquals(versionAfterSync, afterReplay.getVersion(),
                "replay không được bơm thêm một nhịp version nào — đó là điều kiện để nó không đá vào CAS của ai");
        assertEquals(historyAfterSync,
                taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(scene.task().getId()).size());
    }

    /**
     * C9 (msg#57) — sự kiện bền có THẬT SỰ được ghi xuống {@code event_publication} không.
     *
     * <p>Test này tồn tại vì {@code publishDecisionEvent} bọc lời gọi trong {@code try/catch} theo
     * đúng msg#58 ("phát hỏng thì khách vẫn nhận 200"). Cái giá của quy tắc đó là một sự kiện KHÔNG
     * BAO GIỜ phát được — kiểu serializer không nuốt nổi record, listener_id sai — sẽ trông y hệt một
     * request thành công, và bản sao lưu C10 im lặng biến mất khỏi hệ thống. Không có gì trong
     * response nói lên điều đó; chỉ có hàng trong bảng này.
     */
    @Test
    void aDecisionActuallyWritesADurableEventPublicationRow() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        mockMvc.perform(decision(scene, guestIp(), GuestDecision.APPROVE, scene.head().getId(), null))
                .andExpect(status().isOk());

        // Lọc theo versionId của chính fixture, không đếm cả bảng — bài học F08-13.
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM event_publication WHERE event_type LIKE ? AND serialized_event LIKE ?",
                Integer.class, "%GuestDecisionRecordedEvent", "%" + scene.head().getId() + "%");
        assertEquals(1, rows, "không có hàng nào ⇒ sự kiện chưa từng được phát, và try/catch của msg#58 đã nuốt mất");
    }

    /** Backup thực sự VÁ được, chứ không chỉ biết bỏ qua: dựng lại đúng cảnh đường đồng bộ đã thua. */
    @Test
    void theBackupListenerRepairsATaskTheSyncPathFailedToMove() throws Exception {
        Scene scene = newScene(TaskStatusCatalog.REVIEW_A5, false, true);

        // Lật reviewState thẳng ở DB, KHÔNG qua endpoint: mô phỏng đúng trạng thái "quyết định đã
        // commit nhưng phần đồng bộ Task chưa chạy được".
        ReviewVersion head = reload(scene.head());
        head.setReviewState(ReviewState.CHANGES_REQUESTED);
        versionRepository.save(head);
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(scene.task()).getStatus());

        boolean changed = backupService.replay(new GuestDecisionRecordedEvent(
                scene.workspace().getId(), scene.share().getId(), scene.asset().getId(),
                scene.head().getId(), scene.task().getId(), null,
                GuestDecision.REQUEST_CHANGES, ReviewState.CHANGES_REQUESTED, true,
                "decision-" + UUID.randomUUID(), TaskStatusCatalog.REVIEW_A5));

        assertTrue(changed);
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(scene.task()).getStatus());
        assertEquals("CHANGES", reload(scene.task()).getClientReview());
    }
}
