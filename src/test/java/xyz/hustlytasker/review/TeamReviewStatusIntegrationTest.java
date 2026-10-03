package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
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
import xyz.hustlytasker.review.repository.ShareLinkRepository;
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
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F07 Giai đoạn B: C1c (comment), C2 (approve-send), C3 (confirm-fix).
 *
 * <p>Không mock {@code SharesService}/{@code TaskAdminNotifier} — endpoint dùng để verify chính là
 * cái sinh ra ShareLink/notification thật, đúng nguyên tắc "test xanh mà lỗ hổng vẫn còn nguyên" đã
 * ghi ở {@code ReviewPipelineIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TeamReviewStatusIntegrationTest {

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
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private NotificationRepository notificationRepository;

    // ---- fixtures ------------------------------------------------------------------------------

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

    private Task newTask(Workspace workspace, User assignee, String status) {
        return taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID())
                .status(status)
                .workspaceId(workspace.getId())
                .assigneeId(assignee == null ? null : assignee.getId())
                .value(BigDecimal.ZERO)
                .build());
    }

    private ReviewFolder newFolder(Workspace workspace, String taskId) {
        return folderRepository.save(ReviewFolder.builder()
                .workspaceId(workspace.getId())
                .name("root")
                .path("/")
                .depth(0)
                .systemKey("root:" + UUID.randomUUID())
                .taskId(taskId)
                .build());
    }

    private ReviewAsset newAsset(Workspace workspace, ReviewFolder folder, String taskId, User creator) {
        return assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId())
                .workspaceId(workspace.getId())
                .taskId(taskId)
                .name("asset_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO)
                .createdById(creator.getId())
                .build());
    }

    private ReviewVersion newReadyVersion(Workspace workspace, ReviewAsset asset, User uploader) {
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(1)
                .workspaceId(workspace.getId())
                .fileName("v1.mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes(1024L)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(uploader.getId())
                .build());
        asset.setCurrentVersionId(version.getId());
        assetRepository.save(asset);
        return version;
    }

    // ================================================================================ C1c: comment

    @Test
    void createCommentIsRejectedWhenVersionIsNotReady() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        // Editor scope: the file belongs to the editor's own task, so the 409 below is the readiness check, not access.
        Task task = newTask(workspace, editor, TaskStatusCatalog.REVIEW_A2);
        ReviewFolder folder = newFolder(workspace, null);
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(workspace.getId())
                .fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.PROCESSING)
                .reviewState(ReviewState.DRAFT).uploaderId(editor.getId()).build());

        mockMvc.perform(post("/api/v1/review/versions/" + version.getId() + "/comments")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("body", "nhìn ổn"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1152));
    }

    @Test
    void createAndListCommentRoundTrips() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        // Editor scope: an editor comments on the files of their own task.
        Task task = newTask(workspace, editor, TaskStatusCatalog.REVIEW_A2);
        ReviewFolder folder = newFolder(workspace, null);
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);
        ReviewVersion version = newReadyVersion(workspace, asset, editor);

        // Another editor of the same workspace, with no task on this file, can neither comment nor read the thread.
        User otherEditor = newUser("other");
        addMember(workspace, otherEditor, WorkspaceRole.MEMBER);
        mockMvc.perform(post("/api/v1/review/versions/" + version.getId() + "/comments")
                        .with(csrf())
                        .header("Authorization", bearerFor(otherEditor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("body", "không phải task của tôi"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1144));
        mockMvc.perform(get("/api/v1/review/versions/" + version.getId() + "/comments")
                        .header("Authorization", bearerFor(otherEditor)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1144));

        mockMvc.perform(post("/api/v1/review/versions/" + version.getId() + "/comments")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "body", "sửa màu ở giây 3", "timecodeMs", 3000))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.body").value("sửa màu ở giây 3"))
                .andExpect(jsonPath("$.data.timecodeMs").value(3000));

        assertEquals(1, versionRepository.findById(version.getId()).orElseThrow().getCommentCount());

        mockMvc.perform(get("/api/v1/review/versions/" + version.getId() + "/comments")
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void listCommentsIsIdorSafeForAForeignWorkspaceMember() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        ReviewFolder folder = newFolder(workspace, null);
        ReviewAsset asset = newAsset(workspace, folder, null, editor);
        ReviewVersion version = newReadyVersion(workspace, asset, editor);

        User stranger = newUser("stranger");
        Workspace otherWorkspace = newWorkspace();
        addMember(otherWorkspace, stranger, WorkspaceRole.MEMBER);

        mockMvc.perform(get("/api/v1/review/versions/" + version.getId() + "/comments")
                        .header("Authorization", bearerFor(stranger)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1144));
    }

    // ================================================================================ C2: approve-send

    @Test
    void adminApprovesAndSendsToClient() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        User editor = newUser("editor");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, TaskStatusCatalog.REVIEW_A2);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);
        newReadyVersion(workspace, asset, editor);

        // #33 chỉ xác nhận status trong response — clientReview/productLink được ghi ở bridge
        // best-effort SAU KHI response này đã được service tính xong (snapshot chụp trước lúc commit,
        // xem javadoc TaskSentToClientEvent), nên response trả về ở đây chưa thấy 2 field đó dù bridge
        // đã chạy đồng bộ xong trước khi request HTTP thực sự trả lời — verify chúng qua DB ở dưới.
        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));

        Task updated = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A5, updated.getStatus());
        assertEquals("AWAITING", updated.getClientReview());
        assertNotNull(updated.getProductLink());

        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertEquals(1, history.size());
        assertEquals(TaskStatusCatalog.REVIEW_A2, history.get(0).getFromStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A5, history.get(0).getToStatus());
        assertEquals(TaskStatusHistory.Source.INTERNAL, history.get(0).getSource());

        // Bridge (AFTER_COMMIT, chạy đồng bộ trong cùng thread test): ShareLink CLIENT_BOARD phải tồn tại.
        ShareLink share = shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(task.getId(), "CLIENT_BOARD")
                .orElseThrow(() -> new AssertionError("ShareLink CLIENT_BOARD không được tạo"));
        assertTrue(updated.getProductLink().endsWith("/r/" + share.getSlug()));
    }

    /**
     * <b>Ô trống mà bảng rule × path của F08 F6 tìm ra (2026-08-26).</b> Trước lần vá đó,
     * {@code loadAssetTaskContext} chỉ kiểm "có phải thành viên" và "task chưa lưu trữ" — không ai
     * hỏi workspace còn sống không. Nghĩa là một workspace đã nằm trong thùng rác vẫn bấm được
     * "duyệt & gửi khách": lật status Task, tạo share link, và GỬI THƯ RA NGOÀI cho khách hàng.
     *
     * <p>Không một test theo endpoint nào thấy được, vì xét riêng thì endpoint này hoàn toàn đúng —
     * đúng dạng lỗi mà bảng rule × path tồn tại để bắt, và là lần thứ ba dự án gặp nó (F04-8, F05 B2).
     */
    @Test
    void approveSendIsRefusedWhenTheWorkspaceIsInTheTrash() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        User editor = newUser("editor");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, TaskStatusCatalog.REVIEW_A2);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);
        newReadyVersion(workspace, asset, editor);

        workspace.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.save(workspace);

        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(jsonPath("$.code").value(1109));

        // Và không có tác dụng phụ nào: status giữ nguyên, không share link nào được tạo, không thư nào đi.
        assertEquals(TaskStatusCatalog.REVIEW_A2, taskRepository.findById(task.getId()).orElseThrow().getStatus());
        assertTrue(shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(task.getId(), "CLIENT_BOARD").isEmpty(),
                "workspace trong thùng rác không được phát sinh link chia sẻ cho khách");
    }

    /** Nửa còn lại của cùng luật: ĐỌC vẫn phải chạy được — soft-delete là có thể khôi phục. */
    @Test
    void listingCommentsStillWorksWhenTheWorkspaceIsInTheTrash() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        Task task = newTask(workspace, admin, TaskStatusCatalog.REVIEW_A2);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), admin);
        ReviewVersion version = newReadyVersion(workspace, asset, admin);

        mockMvc.perform(post("/api/v1/review/versions/" + version.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("body", "trước khi xoá"))))
                .andExpect(status().isCreated());

        workspace.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.save(workspace);

        mockMvc.perform(get("/api/v1/review/versions/" + version.getId() + "/comments")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        // Nhưng GHI thì không.
        mockMvc.perform(post("/api/v1/review/versions/" + version.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("body", "sau khi xoá"))))
                .andExpect(jsonPath("$.code").value(1109));
    }

    @Test
    void nonAdminAssigneeCannotApproveAndSendEvenThoughTheyAreTheAssignee() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, TaskStatusCatalog.REVIEW_A2);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);
        newReadyVersion(workspace, asset, editor);

        // REVIEW_A5 nằm trong CLIENT_FACING — TaskTransitionGuard chặn MỌI non-admin, kể cả chính
        // assignee. Đây là hành vi khác C3 (admin HOẶC assignee) — xem javadoc TaskSyncServiceImpl.
        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isForbidden());

        assertEquals(TaskStatusCatalog.REVIEW_A2, taskRepository.findById(task.getId()).orElseThrow().getStatus());
    }

    @Test
    void approveSendIsRejectedWhenTaskIsNotReady() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        Task task = newTask(workspace, admin, TaskStatusCatalog.IN_PROGRESS);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), admin);

        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1157));
    }

    @Test
    void approveSendIsRejectedWhenAssetHasNoTask() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        ReviewFolder folder = newFolder(workspace, null);
        ReviewAsset asset = newAsset(workspace, folder, null, admin);

        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1155));
    }

    @Test
    void approveSendIsIdorSafeForAForeignWorkspaceMember() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        Task task = newTask(workspace, admin, TaskStatusCatalog.REVIEW_A2);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), admin);

        User stranger = newUser("stranger");
        Workspace otherWorkspace = newWorkspace();
        addMember(otherWorkspace, stranger, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send")
                        .with(csrf())
                        .header("Authorization", bearerFor(stranger)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1144));
    }

    // ================================================================================ C3: confirm-fix

    @Test
    void assigneeConfirmsInternalFixAndAdminGetsNotified() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        User editor = newUser("editor");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, TaskStatusCatalog.REVIEW_A3);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);
        ReviewVersion version = newReadyVersion(workspace, asset, editor);
        ReviewComment openComment = commentRepository.save(ReviewComment.builder()
                .versionId(version.getId()).body("sửa màu").authorId(admin.getId()).internal(true).build());

        // Non-admin, non-assignee bị chặn trước (admin HOẶC assignee mới được xác nhận).
        User stranger = newUser("stranger");
        addMember(workspace, stranger, WorkspaceRole.MEMBER);
        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/confirm-fix")
                        .with(csrf())
                        .header("Authorization", bearerFor(stranger)))
                .andExpect(status().isForbidden());

        // Chính assignee (non-admin) xác nhận được — khác C2, không cần là admin.
        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/confirm-fix")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A4));

        assertEquals(TaskStatusCatalog.REVIEW_A4, taskRepository.findById(task.getId()).orElseThrow().getStatus());

        // Bridge: comment gốc còn mở phải được resolve, và admin (không phải actor) nhận notification.
        ReviewComment resolved = commentRepository.findById(openComment.getId()).orElseThrow();
        assertNotNull(resolved.getResolvedAt());
        assertEquals(editor.getId(), resolved.getResolvedById());

        assertFalse(notificationRepository.findAll().stream()
                .noneMatch(n -> n.getUserId().equals(admin.getId())));
    }

    @Test
    void confirmFixIsRejectedWhenTaskIsNotInAFeedbackState() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor, TaskStatusCatalog.IN_PROGRESS);
        ReviewFolder folder = newFolder(workspace, task.getId());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);

        mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/confirm-fix")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1158));
    }
}
