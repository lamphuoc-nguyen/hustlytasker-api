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
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.repository.ClientTaskRequestRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.billing.config.BillingProperties;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F09 E3 — tài liệu (ReviewVersion READY) + zip qua HTTP thật, FakeR2Storage làm kho R2 giả. Phạm vi là file của Task khách
 * đã yêu cầu (ClientTaskRequest ACCEPTED → taskId), không phải mọi file của client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalDocumentIntegrationTest {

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
    @Autowired private BillingProperties billingProperties;
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ClientTaskRequestRepository requestRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private JdbcTemplate jdbc;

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

    private String newLink(Integer clientId, String profileId, boolean allowDownload) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId)
                .allowDownload(allowDownload)
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    private record Fixture(Profile profile, Workspace workspace, Integer client, String token, ReviewFolder folder) {
    }

    private Fixture newFixture() {
        return newFixture(true);
    }

    private Fixture newFixture(boolean allowDownload) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId(), allowDownload);
        // VX-R02: what a client may download is the agency's policy now, not the link's `allowDownload` column (which
        // never had a writer). These fixtures mean "the client can take the files" — that is what ALWAYS says.
        setDownloadPolicy(ws.getId(), allowDownload ? "ALWAYS" : "MANUAL");
        return new Fixture(profile, ws, client, token, newFolder(ws.getId()));
    }

    /** VX-R02 — the workspace's client download policy (ALWAYS | AFTER_APPROVAL | MANUAL). */
    private void setDownloadPolicy(String workspaceId, String policy) {
        jdbc.update("INSERT INTO \"WorkspaceSettings\" (\"workspaceId\", \"clientDownloadPolicy\", \"updatedAt\") "
                        + "VALUES (?, ?, now()) ON CONFLICT (\"workspaceId\") DO UPDATE SET \"clientDownloadPolicy\" = ?",
                workspaceId, policy, policy);
    }

    private ReviewFolder newFolder(String workspaceId) {
        return folderRepository.save(ReviewFolder.builder()
                .workspaceId(workspaceId)
                .name("root")
                .path("/")
                .depth(0)
                .systemKey("root-" + UUID.randomUUID())
                .build());
    }

    private Task newTask(Fixture f, Integer clientId) {
        return taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A5)
                .workspaceId(f.workspace().getId())
                .clientId(clientId)
                .build());
    }

    /** Task + yêu cầu ACCEPTED trỏ tới nó — đúng dấu vết F10 accept để lại. */
    private Task newRequestedTask(Fixture f, Integer clientId) {
        Task task = newTask(f, clientId);
        requestRepository.save(ClientTaskRequest.builder()
                .profileId(f.profile().getId())
                .workspaceId(f.workspace().getId())
                .clientId(clientId)
                .title(task.getTitle())
                .status(ClientRequestStatus.ACCEPTED)
                .taskId(task.getId())
                .build());
        return task;
    }

    private ReviewAsset newReadyAsset(Fixture f, Task task, String fileName, byte[] content) {
        return newReadyAsset(f, task, fileName, content, ReviewMediaKind.VIDEO);
    }

    /** Tạo asset gắn Task + đúng 1 version READY, đã "up" nội dung giả lên FakeR2Storage. */
    private ReviewAsset newReadyAsset(Fixture f, Task task, String fileName, byte[] content, ReviewMediaKind kind) {
        String workspaceId = f.workspace().getId();
        String mimeType = kind == ReviewMediaKind.IMAGE ? "image/jpeg" : "video/mp4";
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(f.folder().getId())
                .workspaceId(workspaceId)
                .taskId(task.getId())
                .name(fileName)
                .mediaKind(kind)
                .createdById(UUID.randomUUID().toString())
                .build());

        String r2Key = "review/" + asset.getId() + "/v1";
        fakeR2Storage.putForTest(r2Key, content, mimeType);

        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(1)
                .workspaceId(workspaceId)
                .fileName(fileName)
                .mediaKind(kind)
                .mimeType(mimeType)
                .sizeBytes((long) content.length)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .r2Key(r2Key)
                .uploadedAt(LocalDateTime.now())
                .readyAt(LocalDateTime.now())
                .uploaderId(UUID.randomUUID().toString())
                .build());

        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        // These fixtures are deliverables the client was sent (the task is at A5): the send's own per-cut row. W3 fix
        // (R5): the Files tab offers only a version that went out with a send — see aCutNobodySentIsNeverOffered.
        markSent(f, task, asset.getId());
        return assetRepository.findById(asset.getId()).orElseThrow();
    }

    /** The per-cut row every send writes ({@code TASK_SENT_TO_CLIENT}) — after every version ready so far. */
    private void markSent(Fixture f, Task task, String assetId) {
        jdbc.update("INSERT INTO \"ReviewActivity\" (id, type, \"workspaceId\", \"taskId\", \"assetId\", \"createdAt\") "
                        + "VALUES (?, 'TASK_SENT_TO_CLIENT', ?, ?, ?, ?)",
                UUID.randomUUID().toString(), f.workspace().getId(), task.getId(), assetId, LocalDateTime.now().plusSeconds(1));
    }

    /**
     * Spec v2 R5 (W3 fix): the agency's policy alone (here ALWAYS) offered every READY version of every cut — a v2 back in
     * internal review after V7 was in the client's Files tab, downloadable, though nobody sent it. Only versions that went
     * out with a send are offered (v1 here, listed because the link shows every version); v2 is neither listed, nor
     * presigned, nor zipped. A task closed as Hoàn tất offers what was ready when it closed, sent or not (the admin's
     * approval of its work).
     */
    @Test
    void aCutNobodySentIsNeverOffered() throws Exception {
        Fixture f = newFixture();
        Task task = newRequestedTask(f, f.client());
        ReviewAsset asset = newReadyAsset(f, task, "v1.mp4", "sent".getBytes());
        String v1 = asset.getCurrentVersionId();
        ReviewVersion v2 = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(2).workspaceId(f.workspace().getId()).fileName("v2.mp4")
                .mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(3L)
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .r2Key("review/" + asset.getId() + "/v2").uploadedAt(LocalDateTime.now())
                .readyAt(LocalDateTime.now().plusMinutes(5)).uploaderId(UUID.randomUUID().toString()).build());
        fakeR2Storage.putForTest(v2.getR2Key(), "unsent".getBytes(), "video/mp4");
        assetRepository.setCurrentVersion(asset.getId(), v2.getId());
        jdbc.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.REVIEW_A2, task.getId());

        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].versionId").value(v1));
        mockMvc.perform(get(BASE + f.token() + "/documents/download-links")
                        .param("versionIds", v1, v2.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].versionId").value(v1));
        mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", asset.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound());

        // Closed as Hoàn tất after v2 was ready, without sending it again (the internal path): the admin approved it — v2
        // is offered. (The send of v1 two days ago, v2 ready a day ago; completedAt is the V48 trigger's "now".)
        jdbc.update("UPDATE \"ReviewActivity\" SET \"createdAt\" = ? WHERE \"assetId\" = ? AND type = 'TASK_SENT_TO_CLIENT'",
                LocalDateTime.now().minusDays(2), asset.getId());
        jdbc.update("UPDATE \"ReviewVersion\" SET \"readyAt\" = ? WHERE id = ?", LocalDateTime.now().minusDays(1), v2.getId());
        mockMvc.perform(get(BASE + f.token() + "/documents/download-links")
                        .param("versionIds", v2.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        jdbc.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.COMPLETED, task.getId());
        mockMvc.perform(get(BASE + f.token() + "/documents/download-links")
                        .param("versionIds", v2.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    /** AF A3 (N44 (4)): cổng khách không đi qua guard nhân viên — profile LOCKED (không gói, cưỡng chế bật) vẫn trả 200. */
    @Test
    void theClientPortalKeepsWorkingWhileTheStudioIsLocked() throws Exception {
        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart("2000-01-01T00:00:00");
        try {
            Fixture f = newFixture();
            Task requested = newRequestedTask(f, f.client());
            newReadyAsset(f, requested, "final-cut.mp4", "hello".getBytes());
            mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(1));
        } finally {
            billingProperties.setEnforcementStart(original);
        }
    }

    @Test
    void listDocumentsReturnsOnlyFilesOfTheClientsRequestedTasks() throws Exception {
        Fixture f = newFixture();
        Task requested = newRequestedTask(f, f.client());
        newReadyAsset(f, requested, "final-cut.mp4", "hello".getBytes());

        // Task của chính client nhưng không đến từ yêu cầu nào — không được xuất hiện.
        newReadyAsset(f, newTask(f, f.client()), "unrequested.mp4", "x".getBytes());

        // Task đã yêu cầu nhưng của client khác — không được xuất hiện.
        Integer otherClient = newClient(f.profile().getId());
        newReadyAsset(f, newRequestedTask(f, otherClient), "foreign.mp4", "x".getBytes());

        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].fileName").value("final-cut.mp4"))
                .andExpect(jsonPath("$.data[0].taskId").value(requested.getId()))
                .andExpect(jsonPath("$.data[0].mediaKind").value("VIDEO"))
                .andExpect(jsonPath("$.data[0].currentVersion").value(true))
                .andExpect(jsonPath("$.data[0].previewUrl").doesNotExist())
                // Không lộ khoá lưu trữ nội bộ.
                .andExpect(jsonPath("$.data[0].r2Key").doesNotExist());
    }

    @Test
    void aRequestedTaskMovedToAnotherClientTakesItsFilesWithIt() throws Exception {
        Fixture f = newFixture();
        Task requested = newRequestedTask(f, f.client());
        ReviewAsset asset = newReadyAsset(f, requested, "moved.mp4", "x".getBytes());

        requested.setClientId(newClient(f.profile().getId()));
        taskRepository.save(requested);

        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", asset.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    @Test
    void imagesCarryAPreviewUrl() throws Exception {
        Fixture f = newFixture();
        newReadyAsset(f, newRequestedTask(f, f.client()), "still.jpg", "jpeg".getBytes(), ReviewMediaKind.IMAGE);

        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].mediaKind").value("IMAGE"))
                .andExpect(jsonPath("$.data[0].previewUrl").isNotEmpty());
    }

    /**
     * VX-R02 — "Manual access": nothing is listed or zipped until the team opens downloads for that task. Replaces the
     * old per-link {@code allowDownload} test: that column never had a writer, so it closed Files for every client.
     */
    @Test
    void manualPolicyWithoutAGrantClosesListingLinksAndZipAlike() throws Exception {
        Fixture f = newFixture(false);
        ReviewAsset asset = newReadyAsset(f, newRequestedTask(f, f.client()), "a.mp4", "x".getBytes());

        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", asset.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));

        // The team opens this one task: same client, same link, now with the file on it.
        jdbc.update("UPDATE \"Task\" SET \"clientDownloadGranted\" = true WHERE id = ?",
                assetRepository.findById(asset.getId()).orElseThrow().getTaskId());
        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    /** VX-R02 — the default policy: a deliverable reaches Files once the client has approved it, not before. */
    @Test
    void afterApprovalPolicyListsOnlyWhatTheClientApproved() throws Exception {
        Fixture f = newFixture();
        setDownloadPolicy(f.workspace().getId(), "AFTER_APPROVAL");
        ReviewAsset asset = newReadyAsset(f, newRequestedTask(f, f.client()), "a.mp4", "x".getBytes());

        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(BASE + f.token() + "/documents/download-links")
                        .param("versionIds", asset.getCurrentVersionId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        jdbc.update("UPDATE \"ReviewVersion\" SET \"reviewState\" = 'APPROVED' WHERE id = ?",
                asset.getCurrentVersionId());
        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].versionId").value(asset.getCurrentVersionId()));
    }

    @Test
    void downloadLinksSilentlyOmitVersionIdsOutsideScope() throws Exception {
        Fixture f = newFixture();
        ReviewAsset mine = newReadyAsset(f, newRequestedTask(f, f.client()), "mine.mp4", "abc".getBytes());
        String myVersionId = mine.getCurrentVersionId();
        // Cùng client, nhưng Task không đến từ yêu cầu — id biết trước cũng không đổi được link.
        ReviewAsset unrequested = newReadyAsset(f, newTask(f, f.client()), "unrequested.mp4", "x".getBytes());

        mockMvc.perform(get(BASE + f.token() + "/documents/download-links")
                        .param("versionIds", myVersionId, unrequested.getCurrentVersionId(), UUID.randomUUID().toString())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].versionId").value(myVersionId))
                // attachment theo tên file — mở link là tải, không phát trong tab.
                .andExpect(jsonPath("$.data[0].url").value(containsString("response-content-disposition")));
    }

    @Test
    void zipStreamsTheRequestedAssetsUncompressedAndByteIdentical() throws Exception {
        Fixture f = newFixture();
        Task task = newRequestedTask(f, f.client());
        byte[] contentA = "content of file A".getBytes();
        byte[] contentB = "content of file B, a bit longer".getBytes();
        ReviewAsset assetA = newReadyAsset(f, task, "a.mp4", contentA);
        ReviewAsset assetB = newReadyAsset(f, task, "b.mp4", contentB);

        byte[] zipBytes = mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", assetA.getId(), assetB.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        java.util.Map<String, byte[]> entries = new java.util.HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), zis.readAllBytes());
            }
        }

        assertEquals(2, entries.size());
        assertArrayEquals(contentA, entries.get("a.mp4"));
        assertArrayEquals(contentB, entries.get("b.mp4"));
    }

    @Test
    void zipWithNoValidAssetsReturnsTheUniform404() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", UUID.randomUUID().toString())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    @Test
    void onlyTheCurrentVersionIsZippedEvenWhenShowAllVersionsIsTrueForListing() throws Exception {
        Fixture f = newFixture();
        // showAllVersions mặc định true (Builder.Default) trên newLink helper của test snapshot; ở đây
        // dùng lại token mặc định vì ClientShareLink.showAllVersions default = true.
        ReviewAsset asset = newReadyAsset(f, newRequestedTask(f, f.client()), "v1.mp4", "old".getBytes());

        // Thêm version 2, READY, và trỏ currentVersionId sang nó — v1 vẫn còn nhưng không còn là hiện hành.
        ReviewVersion v2 = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(2)
                .workspaceId(f.workspace().getId())
                .fileName("v2.mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes(3L)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .r2Key("review/" + asset.getId() + "/v2")
                .uploadedAt(LocalDateTime.now())
                .readyAt(LocalDateTime.now())
                .uploaderId(UUID.randomUUID().toString())
                .build());
        fakeR2Storage.putForTest(v2.getR2Key(), "new content".getBytes(), "video/mp4");
        assetRepository.setCurrentVersion(asset.getId(), v2.getId());
        // v2 was sent too (W3 fix, R5: only what was sent is offered).
        markSent(f, taskRepository.findById(asset.getTaskId()).orElseThrow(), asset.getId());

        byte[] zipBytes = mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", asset.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        java.util.List<String> names = new java.util.ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                names.add(entry.getName());
            }
        }
        assertEquals(1, names.size());
        assertTrue(names.contains("v2.mp4"), "zip phải chứa bản HIỆN HÀNH (v2), không phải v1");
    }
}
