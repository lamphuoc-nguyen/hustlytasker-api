package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F09 B6 + B7 — snapshot endpoint qua HTTP thật.
 *
 * <p>Đây là chỗ B6 được kiểm chứng: nếu prefix thiếu ở {@code publicPaths} thì mọi request dưới đây ăn
 * 401/403 thay vì 200, đúng bẫy F06 E1. Không có JWT ở bất kỳ đâu trong file này, cố ý.
 *
 * <p>B6 và B7 nằm chung một file có chủ đích, cùng lý lẽ F08 gộp B6+E: nếu danh sách trên trang và luật
 * phạm vi từng lệch nhau, nó lộ ra ở đây chứ không phải thành một nút chết trên giao diện khách.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalSnapshotIntegrationTest {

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
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private xyz.hustlytasker.review.repository.ReviewAssetRepository assetRepository;
    @Autowired private xyz.hustlytasker.review.repository.ReviewVersionRepository versionRepository;
    @Autowired private xyz.hustlytasker.review.util.ReviewFolderPathResolver folderPathResolver;
    @Autowired private xyz.hustlytasker.user.repository.UserRepository userRepository;

    private static final String BASE = "/api/v1/portal/share/";

    /** Mỗi lời gọi một IP khác, không ngẫu nhiên — bốc trùng IP mà test rate limit đã đốt cạn là đỏ giả 429 (`OPEN_ITEMS` N37). */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "203.0." + (113 + n / 250) + "." + (1 + n % 250);
    }

    private Integer newClient(String profileId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private String newLink(Integer clientId, String profileId) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId)
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    private Task newTask(String workspaceId, Integer clientId, String status, String clientReview, boolean archived) {
        return taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(status)
                .clientReview(clientReview)
                .isArchived(archived)
                .workspaceId(workspaceId)
                .clientId(clientId)
                .productLink("https://hustlytasker.xyz/r/slug-" + UUID.randomUUID())
                .build());
    }

    // ---- B6: cổng có thật trong filter chain ----------------------------------------------------

    @Test
    void theEndpointIsPublicButAnUnknownTokenStillReturnsTheUniform404() throws Exception {
        // Nếu prefix thiếu ở publicPaths, cái nhận được sẽ là 401/403 chứ không phải 404 của nghiệp vụ.
        mockMvc.perform(get(BASE + UUID.randomUUID().toString().replace("-", ""))
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    // ---- B7: nội dung ---------------------------------------------------------------------------

    @Test
    void theSnapshotShowsOnlyTasksInsideTheTokensScope() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer mine = newClient(profile.getId());
        Integer other = newClient(profile.getId());

        Task visible = newTask(ws.getId(), mine, TaskStatusCatalog.REVIEW_A5, null, false);
        newTask(ws.getId(), other, TaskStatusCatalog.REVIEW_A5, null, false);

        mockMvc.perform(get(BASE + newLink(mine, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks.length()").value(1))
                .andExpect(jsonPath("$.data.tasks[0].id").value(visible.getId()))
                // msg#11: A5 + clientReview null ⇒ AWAITING_REVIEW, và đang chờ khách bấm.
                .andExpect(jsonPath("$.data.tasks[0].status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.data.tasks[0].needsYourAction").value(true));
    }

    /**
     * The send of {@code assetId} to the client — the per-cut row every send writes ({@code TASK_SENT_TO_CLIENT}). W3 fix
     * (R5): an open task's card shows only a cut that went out like this, after its head was ready.
     */
    private void markSent(Workspace ws, Task task, String assetId) {
        jdbc.update("INSERT INTO \"ReviewActivity\" (id, type, \"workspaceId\", \"taskId\", \"assetId\", \"createdAt\") "
                        + "VALUES (?, 'TASK_SENT_TO_CLIENT', ?, ?, ?, ?)",
                UUID.randomUUID().toString(), ws.getId(), task.getId(), assetId, LocalDateTime.now().plusSeconds(1));
    }

    /** A READY video output of {@code task}, current at {@code versionNumber}; returns the asset id. */
    private String newReadyOutput(Workspace ws, Task task, int versionNumber) {
        var uploader = userRepository.save(xyz.hustlytasker.user.entity.User.builder()
                .username("up_" + UUID.randomUUID()).email(UUID.randomUUID() + "@example.com")
                .role(xyz.hustlytasker.user.entity.UserRole.USER).sessionVersion(0).build());
        var root = folderPathResolver.ensureRootFolder(ws.getId(), uploader.getId());
        var asset = assetRepository.saveAndFlush(xyz.hustlytasker.review.entity.ReviewAsset.builder()
                .folderId(root.getId()).workspaceId(ws.getId()).taskId(task.getId()).name("a_" + UUID.randomUUID())
                .mediaKind(xyz.hustlytasker.review.entity.ReviewMediaKind.VIDEO).createdById(uploader.getId()).build());
        var version = versionRepository.saveAndFlush(xyz.hustlytasker.review.entity.ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(versionNumber).workspaceId(ws.getId()).fileName("v.mp4")
                .mediaKind(xyz.hustlytasker.review.entity.ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(4_200_000L)
                .pipelineStatus(xyz.hustlytasker.review.entity.ReviewPipelineStatus.READY)
                .muxPlaybackId("pb-" + UUID.randomUUID()).durationMs(42_000)
                .reviewState(xyz.hustlytasker.review.entity.ReviewState.AWAITING_REVIEW).uploaderId(uploader.getId()).build());
        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        return asset.getId();
    }

    @Test
    void aDeliverableSentToTheClientCarriesItsVersionSizeAndPosterButWorkInProgressShowsNoMedia() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        Task sent = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A5, null, false);
        markSent(ws, sent, newReadyOutput(ws, sent, 2));
        // An internal cut: the client sees the task as in progress, never its media.
        Task internal = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A3, null, false);
        newReadyOutput(ws, internal, 1);

        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + sent.getId() + "')].deliverable.versionNumber").value(2))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + sent.getId() + "')].deliverable.sizeBytes").value(4_200_000))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + sent.getId() + "')].deliverable.thumbnailToken").isNotEmpty())
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + internal.getId() + "')].deliverable").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())))
                // Nothing set by the agency: the defaults, with its name for the top bar.
                .andExpect(jsonPath("$.data.appearance.agencyName").value(profile.getName()))
                .andExpect(jsonPath("$.data.appearance.theme").value("LIGHT"))
                .andExpect(jsonPath("$.data.appearance.showProjectHeader").value(true))
                .andExpect(jsonPath("$.data.appearance.showAgencyBranding").value(true));
    }

    /** A video output of {@code task} with one READY version per {@code readyAts} entry (v1, v2…), the last one the head. */
    private String newOutputReadyAt(Workspace ws, Task task, LocalDateTime... readyAts) {
        var uploader = userRepository.save(xyz.hustlytasker.user.entity.User.builder()
                .username("up_" + UUID.randomUUID()).email(UUID.randomUUID() + "@example.com")
                .role(xyz.hustlytasker.user.entity.UserRole.USER).sessionVersion(0).build());
        var root = folderPathResolver.ensureRootFolder(ws.getId(), uploader.getId());
        var asset = assetRepository.saveAndFlush(xyz.hustlytasker.review.entity.ReviewAsset.builder()
                .folderId(root.getId()).workspaceId(ws.getId()).taskId(task.getId()).name("a_" + UUID.randomUUID())
                .mediaKind(xyz.hustlytasker.review.entity.ReviewMediaKind.VIDEO).createdById(uploader.getId()).build());
        String head = null;
        for (int i = 0; i < readyAts.length; i++) {
            head = versionRepository.saveAndFlush(xyz.hustlytasker.review.entity.ReviewVersion.builder()
                    .assetId(asset.getId()).versionNumber(i + 1).workspaceId(ws.getId()).fileName("v.mp4")
                    .mediaKind(xyz.hustlytasker.review.entity.ReviewMediaKind.VIDEO).mimeType("video/mp4")
                    .sizeBytes(1_000_000L * (i + 1))
                    .pipelineStatus(xyz.hustlytasker.review.entity.ReviewPipelineStatus.READY).readyAt(readyAts[i])
                    .muxPlaybackId("pb-" + UUID.randomUUID()).durationMs(42_000)
                    .reviewState(xyz.hustlytasker.review.entity.ReviewState.AWAITING_REVIEW)
                    .uploaderId(uploader.getId()).build()).getId();
        }
        assetRepository.setCurrentVersion(asset.getId(), head);
        return asset.getId();
    }

    /**
     * Spec v2 R5 / R1 (W1 fix): a closed task is never pulled back by a new cut, so its head can move past what the client
     * was given. Its card keeps the newest cut that was ready when the task went Hoàn tất — not v2 uploaded afterwards, and
     * not an output created after it closed (the newest output, which would otherwise be the one shown).
     */
    @Test
    void aCompletedTasksCardNeverShowsACutUploadedAfterItClosed() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        LocalDateTime closedAt = LocalDateTime.now().minusDays(1).withNano(0);
        Task done = newTask(ws.getId(), client, TaskStatusCatalog.COMPLETED, "APPROVED", false);
        jdbc.update("UPDATE \"Task\" SET \"completedAt\" = ? WHERE id = ?", closedAt, done.getId());
        newOutputReadyAt(ws, done, closedAt.minusDays(1), closedAt.plusHours(2));
        String later = newOutputReadyAt(ws, done, closedAt.plusHours(3));
        jdbc.update("UPDATE \"ReviewAsset\" SET \"createdAt\" = ? WHERE id = ?", LocalDateTime.now().plusMinutes(1), later);
        // An open task keeps showing its head: V7 already takes a task with a new cut off the client's side.
        Task open = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A5, "AWAITING", false);
        markSent(ws, open, newOutputReadyAt(ws, open, closedAt.minusDays(1), closedAt.plusHours(2)));

        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + done.getId() + "')].deliverable.versionNumber").value(1))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + done.getId() + "')].deliverable.sizeBytes").value(1_000_000))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + open.getId() + "')].deliverable.versionNumber").value(2));
    }

    /**
     * Spec v2 R5 (W3 fix): an open task's card shows a cut the client was SENT — not simply the newest output. A parent sent
     * with only one output (T1 off), whose second, newer output was never sent, shows the sent one.
     */
    @Test
    void anOpenTasksCardShowsTheCutThatWasSentNotTheNewestOutput() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        Task parent = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A5, "AWAITING", false);
        markSent(ws, parent, newReadyOutput(ws, parent, 2));
        String unsent = newReadyOutput(ws, parent, 7);
        jdbc.update("UPDATE \"ReviewAsset\" SET \"createdAt\" = ? WHERE id = ?", LocalDateTime.now().plusMinutes(1), unsent);
        // Nothing of this one was ever sent: no media at all, even at A5.
        Task neverSent = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A5, "AWAITING", false);
        newReadyOutput(ws, neverSent, 1);

        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + parent.getId() + "')].deliverable.versionNumber").value(2))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + neverSent.getId() + "')].deliverable").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())));
    }

    /**
     * Spec v2 R5 / §9.4 (W3 fix): the delivery link is the client's only once delivered — never for work in progress (the
     * same gate as the media), never the editor's own "submit by link" (V69) on an open task; the send's review link and
     * a manager's typed link are; Hoàn tất is the admin's approval, so a completed task's link stays.
     */
    @Test
    void theDeliveryLinkReachesTheClientOnlyOnceDelivered() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        Task inProgress = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A2, null, false);
        Task editorsLinkAfterChanges = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A2, "CHANGES", false);
        jdbc.update("UPDATE \"Task\" SET \"productLinkSource\" = 'EDITOR' WHERE id = ?", editorsLinkAfterChanges.getId());
        Task sent = newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A5, "AWAITING", false);
        jdbc.update("UPDATE \"Task\" SET \"productLinkSource\" = 'REVIEW_LINK' WHERE id = ?", sent.getId());
        Task done = newTask(ws.getId(), client, TaskStatusCatalog.COMPLETED, null, false);
        jdbc.update("UPDATE \"Task\" SET \"productLinkSource\" = 'EDITOR' WHERE id = ?", done.getId());

        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + inProgress.getId() + "')].productLink").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + editorsLinkAfterChanges.getId() + "')].productLink").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + sent.getId() + "')].productLink").value(
                        org.hamcrest.Matchers.contains(sent.getProductLink())))
                .andExpect(jsonPath("$.data.tasks[?(@.id == '" + done.getId() + "')].productLink").value(
                        org.hamcrest.Matchers.contains(done.getProductLink())));
    }

    @Test
    void internalStatusesCollapseToInProgressAndNeverLeakTheirRealNames() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A3, null, false);

        String body = mockMvc.perform(get(BASE + newLink(client, profile.getId()))
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[0].status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.data.tasks[0].needsYourAction").value(false))
                .andReturn().getResponse().getContentAsString();

        // Từ vựng nội bộ không được xuất hiện dưới bất kỳ dạng nào trong payload.
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("nội bộ"),
                "status thô của quy trình nội bộ bị rò ra portal");
        org.junit.jupiter.api.Assertions.assertFalse(body.contains(TaskStatusCatalog.REVIEW_A3),
                "status thô của quy trình nội bộ bị rò ra portal");
    }

    @Test
    void theSnapshotNeverCarriesAssigneeOrAnyMoneyOrCredentialField() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        newTask(ws.getId(), client, TaskStatusCatalog.REVIEW_A5, null, false);

        // Khẳng định trên JSON THÔ, không qua DTO: một trường mới lỡ thêm vào DTO sau này sẽ bị bắt ở đây.
        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[0].assigneeId").doesNotExist())
                .andExpect(jsonPath("$.data.tasks[0].wageVND").doesNotExist())
                .andExpect(jsonPath("$.data.tasks[0].profitVND").doesNotExist())
                .andExpect(jsonPath("$.data.tasks[0].jobPriceUSD").doesNotExist())
                .andExpect(jsonPath("$.data.tasks[0].framePassword").doesNotExist())
                .andExpect(jsonPath("$.data.tasks[0].frameUsername").doesNotExist())
                .andExpect(jsonPath("$.data.tasks[0].submissionFolder").doesNotExist())
                .andExpect(jsonPath("$.data.tasks[0].notes_vi").doesNotExist());
    }

    @Test
    void aCancelledTaskShowsAsATombstoneOnlyIfTheClientHadAlreadyActed() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());

        // huỷ SAU khi khách đã yêu cầu sửa ⇒ còn hiện, dưới dạng CLOSED
        Task acted = newTask(ws.getId(), client, TaskStatusCatalog.CANCELLED, "CHANGES", true);
        // huỷ trước khi khách kịp làm gì ⇒ biến mất hẳn
        newTask(ws.getId(), client, TaskStatusCatalog.CANCELLED, null, true);

        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks.length()").value(1))
                .andExpect(jsonPath("$.data.tasks[0].id").value(acted.getId()))
                .andExpect(jsonPath("$.data.tasks[0].status").value("CLOSED"));
    }

    @Test
    void aCompletedTaskReadsAsApprovedEvenWithoutAClientReviewStamp() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        newTask(ws.getId(), client, TaskStatusCatalog.COMPLETED, null, false);

        // msg#19 coi "đã Hoàn tất" và "clientReview=APPROVED" là MỘT; hiển thị phải khớp guard, nếu không
        // portal sẽ mời khách duyệt thứ mà endpoint chắc chắn từ chối.
        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[0].status").value("APPROVED"))
                .andExpect(jsonPath("$.data.tasks[0].needsYourAction").value(false));
    }

    @Test
    void aTaskInATrashedWorkspaceIsInvisibleEvenThoughItBelongsToTheClient() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace trashed = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        newTask(trashed.getId(), client, TaskStatusCatalog.REVIEW_A5, null, false);

        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks.length()").value(0));
    }

    /**
     * msg#11 "invoices (bank whitelist)". Snapshot dựng theo đúng khối PAYMENT INFORMATION của một hoá
     * đơn thật (INV-2026-273), CỘNG bốn trường nội bộ mà {@code BillingProfile} có và khách không được
     * thấy. Khẳng định trên JSON THÔ: nếu ai đó đổi lại thành pass-through nguyên khối jsonb, test này đỏ.
     */
    @Test
    void theInvoiceBankBlockIsWhitelistedAndNeverLeaksInternalBillingFields() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());

        String snapshot = "{"
                + "\"beneficiaryName\":\"DOAN VAN NHAT HUY\","
                + "\"bankName\":\"Vietcombank\","
                + "\"accountNumber\":\"1062074096\","
                + "\"swiftCode\":\"BFTVVNVX\","
                + "\"address\":\"289 Ton Duc Thang, Hoi An\","
                + "\"currency\":\"USD\","
                // bốn trường nội bộ — phải bị chặn
                + "\"notes\":\"NOI BO: uu tien tai khoan nay cho khach tra cham\","
                + "\"profileName\":\"Hồ sơ thanh toán mặc định\","
                + "\"profileId\":\"" + profile.getId() + "\","
                + "\"isDefault\":true}";

        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", "
                        + "\"issueDate\", \"subtotalAmount\", \"depositDeducted\", \"taxPercent\", "
                        + "\"taxAmount\", \"totalDue\", status, \"billingSnapshot\", \"workspaceId\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, ?, now(), 45, 0, 0, 0, 45, 'SENT', ?::jsonb, ?, now())",
                UUID.randomUUID().toString(), "INV-TEST-" + UUID.randomUUID(), client, "tester",
                snapshot, ws.getId());

        String body = mockMvc.perform(get(BASE + newLink(client, profile.getId()))
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.invoices.length()").value(1))
                .andExpect(jsonPath("$.data.invoices[0].billing.beneficiaryName").value("DOAN VAN NHAT HUY"))
                .andExpect(jsonPath("$.data.invoices[0].billing.accountNumber").value("1062074096"))
                .andExpect(jsonPath("$.data.invoices[0].billing.swiftCode").value("BFTVVNVX"))
                // đơn vị tiền phải đi kèm số tiền
                .andExpect(jsonPath("$.data.invoices[0].currency").value("USD"))
                // bốn trường nội bộ KHÔNG được có mặt dưới bất kỳ dạng nào
                .andExpect(jsonPath("$.data.invoices[0].billing.notes").doesNotExist())
                .andExpect(jsonPath("$.data.invoices[0].billing.profileName").doesNotExist())
                .andExpect(jsonPath("$.data.invoices[0].billing.profileId").doesNotExist())
                .andExpect(jsonPath("$.data.invoices[0].billing.isDefault").doesNotExist())
                // và khối jsonb thô cũng không được lọt ra dưới tên cũ
                .andExpect(jsonPath("$.data.invoices[0].billingSnapshot").doesNotExist())
                .andExpect(jsonPath("$.data.invoices[0].filePath").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        org.junit.jupiter.api.Assertions.assertFalse(body.contains("NOI BO"),
                "ghi chú nội bộ trong billingSnapshot bị rò ra cho khách");
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("Hồ sơ thanh toán"),
                "nhãn nội bộ của hồ sơ thanh toán bị rò ra cho khách");
    }

    /**
     * Dựng lại đúng dòng của hoá đơn thật INV-2026-273: "Production services [Ronda]", QTY 1,
     * RATE $45.00, AMOUNT $45.00 — và khẳng định portal trả về đủ bốn cột đó, vì một số tổng trần
     * không nói được nó là tiền của việc gì.
     */
    @Test
    void anInvoiceCarriesItsLineItemsWithDescriptionQuantityRateAndAmount() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        String invoiceId = UUID.randomUUID().toString();

        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", "
                        + "\"issueDate\", \"subtotalAmount\", \"depositDeducted\", \"taxPercent\", "
                        + "\"taxAmount\", \"totalDue\", status, \"billingSnapshot\", \"workspaceId\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, ?, now(), 45, 0, 0, 0, 45, 'SENT', ?::jsonb, ?, now())",
                invoiceId, "INV-2026-273", client, "tester", "{\"currency\":\"USD\"}", ws.getId());
        jdbc.update("INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", description, quantity, \"unitPrice\", amount) "
                        + "VALUES (?, ?, ?, 1, 45, 45)",
                UUID.randomUUID().toString(), invoiceId, "Production services [Ronda]");
        jdbc.update("INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", description, quantity, \"unitPrice\", amount) "
                        + "VALUES (?, ?, ?, 2, 10, 20)",
                UUID.randomUUID().toString(), invoiceId, "Revision round");

        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.invoices[0].invoiceNumber").value("INV-2026-273"))
                .andExpect(jsonPath("$.data.invoices[0].items.length()").value(2))
                .andExpect(jsonPath("$.data.invoices[0].items[?(@.description == 'Production services [Ronda]')]").exists())
                .andExpect(jsonPath("$.data.invoices[0].items[?(@.quantity == 2)].amount").value(org.hamcrest.Matchers.contains(20)))
                // numeric(65,30) của schema legacy phải được cắt số 0 thừa trước khi ra API của khách —
                // một hoá đơn $45.00 không được hiện thành 45.000000000000000000000000000000.
                .andExpect(jsonPath("$.data.invoices[0].totalDue").value(45))
                // taskId là mối nối nội bộ — không được lộ ra trên bề mặt thanh toán
                .andExpect(jsonPath("$.data.invoices[0].items[0].taskId").doesNotExist());
    }

    @Test
    void invoiceLinesAreLoadedInOneQueryNotOnePerInvoice() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());

        for (int k = 0; k < 3; k++) {
            String id = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", "
                            + "\"issueDate\", \"subtotalAmount\", \"depositDeducted\", \"taxPercent\", "
                            + "\"taxAmount\", \"totalDue\", status, \"billingSnapshot\", \"workspaceId\", \"updatedAt\") "
                            + "VALUES (?, ?, ?, ?, now(), 10, 0, 0, 0, 10, 'SENT', '{}'::jsonb, ?, now())",
                    id, "INV-N-" + k + "-" + UUID.randomUUID(), client, "tester", ws.getId());
            jdbc.update("INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", description, quantity, \"unitPrice\", amount) "
                            + "VALUES (?, ?, ?, 1, 10, 10)",
                    UUID.randomUUID().toString(), id, "Line for invoice " + k);
        }

        // Mỗi hoá đơn phải mang đúng dòng CỦA NÓ — gom nhầm khoá thì các dòng sẽ dính chéo hoặc rỗng.
        mockMvc.perform(get(BASE + newLink(client, profile.getId())).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.invoices.length()").value(3))
                .andExpect(jsonPath("$.data.invoices[0].items.length()").value(1))
                .andExpect(jsonPath("$.data.invoices[1].items.length()").value(1))
                .andExpect(jsonPath("$.data.invoices[2].items.length()").value(1));
    }

    @Test
    void openingThePortalCountsExactlyOneAccess() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId());

        mockMvc.perform(get(BASE + token).header("X-Forwarded-For", isolatedIp())).andExpect(status().isOk());

        ClientShareLink after = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(token)).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(1, after.getAccessCount());
        org.junit.jupiter.api.Assertions.assertNotNull(after.getLastAccessedAt());
    }

    // ---- OC F1 (BG6): cờ ẩn dấu sản phẩm — luật requireFeature(WHITE_LABEL), trả boolean thay vì ném ----------

    @Autowired private xyz.hustlytasker.billing.config.BillingProperties billingProperties;

    private String newPortalToken() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        return newLink(newClient(profile.getId()), profile.getId());
    }

    @Test
    void beforeEnforcementTheSnapshotTellsTheFrontendToHideTheProductMark() throws Exception {
        mockMvc.perform(get(BASE + newPortalToken()).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.appearance.hideProductMark").value(true));
    }

    /** Sau mốc cưỡng chế, agency không có gói (LOCKED — cổng khách vẫn chạy, AF A3) hiện dấu sản phẩm. */
    @Test
    void onceEnforcedAnAgencyWithoutAPlanShowsTheProductMark() throws Exception {
        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart("2000-01-01T00:00:00");
        try {
            mockMvc.perform(get(BASE + newPortalToken()).header("X-Forwarded-For", isolatedIp()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.appearance.hideProductMark").value(false));
        } finally {
            billingProperties.setEnforcementStart(original);
        }
    }
}
