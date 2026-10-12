package xyz.hustlytasker.review;

import org.junit.jupiter.api.BeforeEach;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.media.MuxPlaybackTokenIssuer;
import xyz.hustlytasker.review.media.MuxSignatureVerifier;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
 * F06 Giai đoạn E (webhook + xử lý bất đồng bộ) và bước 6 (phát vé xem).
 *
 * <p>Điểm quan trọng về cách test này được viết: nó KHÔNG mock {@code MuxSignatureVerifier} đi. Nó
 * dựng payload đúng hình dạng Mux, ký bằng chính verifier thật, rồi POST vào đúng endpoint thật. Mock
 * lớp verifier nghĩa là cơ chế bảo vệ duy nhất của một endpoint {@code permitAll} không bao giờ được
 * chạy trong test — đúng loại "test xanh mà lỗ hổng vẫn còn nguyên".
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewPipelineIntegrationTest {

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
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private WebhookEventRepository webhookEventRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private FakeMuxService fakeMuxService;
    @Autowired private MuxSignatureVerifier signatureVerifier;
    @Autowired private MuxPlaybackTokenIssuer tokenIssuer;

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
        fakeMuxService.reset();
    }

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

    /**
     * Editor scope: these tests upload at the workspace root, which an editor (MEMBER) can't; the pipeline itself is
     * role-agnostic, so the uploader joins as a workspace ADMIN.
     */
    private void addMember(Workspace workspace, User user) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
    }

    /**
     * Chờ một điều kiện thành đúng, tối đa 15s.
     *
     * <p>Cần thiết vì {@code @ApplicationModuleListener} chạy BẤT ĐỒNG BỘ: request HTTP trả về ngay
     * khi transaction commit, còn phần giao việc cho Mux / áp dụng webhook chạy trên thread khác. Đó
     * là hành vi mong muốn ở production (Mux không phải chờ ta, và ta không giữ request của người
     * dùng trong lúc gọi API bên ngoài) — nhưng nó có nghĩa là assert ngay sau request là một cuộc đua.
     */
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

    private ReviewVersion awaitPipelineStatus(String versionId, ReviewPipelineStatus expected) {
        awaitUntil("version " + versionId + " sang " + expected,
                () -> versionRepository.findById(versionId)
                        .map(v -> v.getPipelineStatus() == expected).orElse(false));
        return versionRepository.findById(versionId).orElseThrow();
    }

    /** Magic bytes của zip ("PK") + chữ — 16 byte; dùng chung cho sizeBytes khai báo và nội dung PUT (AF A1.1). */
    private static final String TROJAN_ZIP = "PK not a video";

    private static byte[] mp4Bytes() {
        byte[] head = new byte[64];
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, head, 4, 4);
        System.arraycopy("isom".getBytes(StandardCharsets.US_ASCII), 0, head, 8, 4);
        return head;
    }

    /** Đưa một video VIDEO đi hết bước 1-3: initiate → browser PUT → complete → PROCESSING + có muxAssetId. */
    private String uploadVideoUntilProcessing(User editor, Workspace workspace, String fileName) throws Exception {
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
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

        // Listener chạy bất đồng bộ — chờ nó giao việc xong cho Mux rồi mới trả về.
        awaitUntil("versionId=" + versionId + " được gắn muxAssetId",
                () -> versionRepository.findById(versionId).map(v -> v.getMuxAssetId() != null).orElse(false));
        return versionId;
    }

    private String sendWebhook(Map<String, Object> payload, long timestampSeconds) throws Exception {
        String body = objectMapper.writeValueAsString(payload);
        return mockMvc.perform(post("/api/v1/webhooks/mux")
                        .header("Mux-Signature", signatureVerifier.sign(body, timestampSeconds))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    // ---- E2: giao việc cho Mux --------------------------------------------------------------------

    @Test
    void aCompletedVideoIsHandedToMuxWithItsVersionIdAsPassthrough() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("dispatch");
        addMember(workspace, editor);

        String versionId = uploadVideoUntilProcessing(editor, workspace, "scene.mp4");

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertNotNull(version.getMuxAssetId());

        // passthrough là DÂY NỐI DUY NHẤT giữa sự kiện của Mux và hàng dữ liệu của ta — mất nó thì
        // webhook về không biết phải cập nhật version nào.
        FakeMuxService.CreatedAsset asset = fakeMuxService.requireAsset(version.getMuxAssetId());
        assertEquals(versionId, asset.passthrough());
        // Và Mux được đưa một URL để tự kéo, không phải được đẩy byte qua VPS.
        assertTrue(asset.inputUrl().contains(version.getR2Key()));
    }

    @Test
    void aFileThatIsNotReallyVideoNeverReachesMux() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("fake-mp4");
        addMember(workspace, editor);

        MvcResult initiated = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "fileName", "trojan.mp4",
                                "mimeType", "video/mp4",
                                // AF A1.1: complete so kích thước thật với số khai — khai đúng số byte sẽ PUT lên R2 giả.
                                "sizeBytes", (long) TROJAN_ZIP.getBytes(java.nio.charset.StandardCharsets.UTF_8).length))))
                .andExpect(status().isCreated()).andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();

        // Client khai video/mp4, nhưng thứ thật sự nằm trên R2 là một file zip.
        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), TROJAN_ZIP, "video/mp4");

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk());

        ReviewVersion after = awaitPipelineStatus(versionId, ReviewPipelineStatus.FAILED);
        assertTrue(after.getErrorMessage().contains("không phải video"));
        // Quan trọng nhất: không có asset nào được tạo trên Mux, nên không tốn tiền encode cho rác.
        assertEquals(null, after.getMuxAssetId());
    }

    // ---- E1 + E3: webhook -------------------------------------------------------------------------

    @Test
    void aReadyWebhookMakesTheVideoPlayableAndTellsTheUploader() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("ready");
        addMember(workspace, editor);
        String versionId = uploadVideoUntilProcessing(editor, workspace, "ready.mp4");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();

        sendWebhook(fakeMuxService.readyWebhookPayload("evt_" + UUID.randomUUID(), muxAssetId),
                Instant.now().getEpochSecond());

        ReviewVersion version = awaitPipelineStatus(versionId, ReviewPipelineStatus.READY);
        assertEquals(ReviewState.AWAITING_REVIEW, version.getReviewState());
        assertNotNull(version.getMuxPlaybackId());
        assertNotNull(version.getReadyAt());
        // Metadata đọc ra từ chính payload webhook (extractReadyMeta), không phải gọi lại Mux.
        assertEquals(12500, version.getDurationMs());
        assertEquals(1920, version.getWidth());
        assertEquals(1080, version.getHeight());
        // ...TRỪ codec: asset object của Mux không có trường nào như vậy, nên hai cột này chỉ được
        // điền nhờ một lời gọi RIÊNG tới input-info. Trước 2026-08-25 chúng luôn null trong
        // production và không test nào phát hiện, vì payload dựng tay của unit test có bịa thêm
        // trường "codec" mà Mux thật không gửi. Assert ở đây là chốt chặn cho đường thật.
        assertEquals("h264", version.getVideoCodec());
        assertEquals("aac", version.getAudioCodec());

        ReviewAsset asset = assetRepository.findById(version.getAssetId()).orElseThrow();
        assertEquals(versionId, asset.getCurrentVersionId());

        awaitUntil("uploader nhận được thông báo VIDEO_VERSION_UPLOADED", () -> notificationRepository.findAll().stream()
                .anyMatch(n -> editor.getId().equals(n.getUserId())
                        && n.getType() == NotificationType.VIDEO_VERSION_UPLOADED));
        List<Notification> notifications = notificationRepository.findAll().stream()
                .filter(n -> editor.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == NotificationType.VIDEO_VERSION_UPLOADED)
                .toList();
        assertEquals(1, notifications.size(), () -> "notifications in DB: " + notificationRepository.findAll().stream()
                .map(n -> n.getUserId() + "/" + n.getType()).toList());
    }

    @Test
    void theSameWebhookDeliveredTwiceIsOnlyAppliedOnce() throws Exception {
        // Mux retry mọi webhook nó không nhận được 200, nên nhận trùng là chuyện thường ngày chứ
        // không phải sự cố.
        Workspace workspace = newWorkspace();
        User editor = newUser("dupe-hook");
        addMember(workspace, editor);
        String versionId = uploadVideoUntilProcessing(editor, workspace, "dupe.mp4");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        String eventId = "evt_" + UUID.randomUUID();
        Map<String, Object> payload = fakeMuxService.readyWebhookPayload(eventId, muxAssetId);

        String first = sendWebhook(payload, Instant.now().getEpochSecond());
        String second = sendWebhook(payload, Instant.now().getEpochSecond());

        assertTrue(first.contains("\"processed\":true"));
        // Lần hai vẫn 200 (Mux cần biết là đã nhận) nhưng KHÔNG chạy lại gì cả.
        assertTrue(second.contains("\"processed\":false"));

        awaitUntil("webhook " + eventId + " được đánh dấu processedAt",
                () -> webhookEventRepository.findById(eventId).map(e -> e.getProcessedAt() != null).orElse(false));
        // Spec v2 §15: the uploader's notice is written right AFTER the READY commit (it can no longer roll READY back),
        // so wait for it — then make sure the duplicate delivery did not add a second one.
        awaitUntil("uploader được báo", () -> notificationRepository.findAll().stream()
                .anyMatch(n -> editor.getId().equals(n.getUserId()) && n.getType() == NotificationType.VIDEO_VERSION_UPLOADED));
        assertEquals(1, notificationRepository.findAll().stream()
                .filter(n -> editor.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == NotificationType.VIDEO_VERSION_UPLOADED)
                .count());
    }

    @Test
    void anErroredWebhookFailsTheVersionWithMuxsOwnReason() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("errored");
        addMember(workspace, editor);
        String versionId = uploadVideoUntilProcessing(editor, workspace, "broken.mp4");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();

        sendWebhook(fakeMuxService.erroredWebhookPayload(
                "evt_" + UUID.randomUUID(), muxAssetId, "Input file is corrupted"),
                Instant.now().getEpochSecond());

        ReviewVersion version = awaitPipelineStatus(versionId, ReviewPipelineStatus.FAILED);
        assertEquals("Input file is corrupted", version.getErrorMessage());

        // AC20 / spec v2 §11: the uploader is told to upload again — in-app, once.
        awaitUntil("người up được báo xử lý thất bại", () -> failedNoticesFor(editor).size() == 1);
        // 11-2 (W5-A): its own type (V71), English, with the task to open when the cut belongs to one.
        Notification failed = failedNoticesFor(editor).get(0);
        assertEquals("Version 1 failed to process — please upload it again", failed.getTitle());
        assertEquals(NotificationType.VIDEO_VERSION_FAILED, failed.getType());
        assertEquals(assetRepository.findById(version.getAssetId()).orElseThrow().getTaskId(), failed.getTaskId());
        assertTrue(!failed.isArchived(), "VERSION_FAILED is a locked matrix row: always in the inbox");

        // R8: a redelivered errored webhook (a new event id from Mux) changes nothing and tells nobody again.
        String again = "evt_" + UUID.randomUUID();
        sendWebhook(fakeMuxService.erroredWebhookPayload(again, muxAssetId, "Input file is corrupted"),
                Instant.now().getEpochSecond());
        awaitUntil("webhook lỗi lần hai đã xử lý", () -> webhookEventRepository.findById(again)
                .map(e -> e.getProcessedAt() != null).orElse(false));
        assertEquals(1, failedNoticesFor(editor).size());
    }

    private List<Notification> failedNoticesFor(User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == NotificationType.VIDEO_VERSION_FAILED)
                .toList();
    }

    @Test
    void aWebhookWithABadSignatureChangesNothing() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("forged");
        addMember(workspace, editor);
        String versionId = uploadVideoUntilProcessing(editor, workspace, "forged.mp4");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        String body = objectMapper.writeValueAsString(
                fakeMuxService.readyWebhookPayload("evt_forged", muxAssetId));

        // Endpoint này permitAll — bất kỳ ai cũng POST được. Chữ ký là thứ DUY NHẤT ngăn người lạ tự
        // tuyên bố "video này sẵn sàng rồi".
        mockMvc.perform(post("/api/v1/webhooks/mux")
                        .header("Mux-Signature", "t=" + Instant.now().getEpochSecond() + ",v1=deadbeef")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        assertEquals(ReviewPipelineStatus.PROCESSING,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
        assertFalse(webhookEventRepository.findById("evt_forged").isPresent());
    }

    @Test
    void anEmptyPostIsRejectedAsUnauthorizedNotAsAServerError() throws Exception {
        // Endpoint webhook là bề mặt CÔNG KHAI duy nhất của F06, nên nó gặp đủ loại rác: scanner,
        // health check, người gõ nhầm. Một POST không thân, không header phải rơi vào đúng nhánh
        // 401 như mọi chữ ký hỏng khác — không phải 500 kèm stack trace trong log.
        // Tìm ra 2026-08-25, đúng phút đầu tiên endpoint này nằm sau một tunnel công khai.
        // Đếm trước/sau thay vì assert 0: class này dùng chung một database cho mọi test.
        long ledgerBefore = webhookEventRepository.count();

        mockMvc.perform(post("/api/v1/webhooks/mux"))
                .andExpect(status().isUnauthorized());

        assertEquals(ledgerBefore, webhookEventRepository.count());
    }

    @Test
    void aReplayedWebhookOutsideTheTimeWindowIsRejected() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("replay");
        addMember(workspace, editor);
        String versionId = uploadVideoUntilProcessing(editor, workspace, "replay.mp4");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        Map<String, Object> payload = fakeMuxService.readyWebhookPayload("evt_replay", muxAssetId);
        String body = objectMapper.writeValueAsString(payload);

        // Chữ ký ĐÚNG, chỉ là của 10 phút trước — vượt cửa sổ 5 phút.
        long tenMinutesAgo = Instant.now().minusSeconds(600).getEpochSecond();
        mockMvc.perform(post("/api/v1/webhooks/mux")
                        .header("Mux-Signature", signatureVerifier.sign(body, tenMinutesAgo))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        assertEquals(ReviewPipelineStatus.PROCESSING,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
    }

    @Test
    void theWebhookEndpointIsReachableWithoutAuthOrCsrfToken() throws Exception {
        // Path phải nằm trong CẢ publicPaths LẪN csrf.ignoringRequestMatchers. Thiếu vế CSRF thì Mux
        // ăn 403 rỗng — và không có gì trong tầng webhook cho thấy nguyên nhân.
        String body = "{\"id\":\"evt_shape\",\"type\":\"video.asset.ready\",\"data\":{}}";

        mockMvc.perform(post("/api/v1/webhooks/mux")
                        .header("Mux-Signature", signatureVerifier.sign(body, Instant.now().getEpochSecond()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    // ---- Bước 6: phát vé xem ----------------------------------------------------------------------

    @Test
    void aReadyVideoHandsBackATicketThatOpensExactlyThatVideo() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("ticket");
        addMember(workspace, editor);
        String versionId = uploadVideoUntilProcessing(editor, workspace, "playable.mp4");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        sendWebhook(fakeMuxService.readyWebhookPayload("evt_" + UUID.randomUUID(), muxAssetId),
                Instant.now().getEpochSecond());
        awaitPipelineStatus(versionId, ReviewPipelineStatus.READY);

        MvcResult result = mockMvc.perform(get("/api/v1/review/versions/" + versionId + "/playback")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.thumbnailToken").isNotEmpty())
                .andReturn();

        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        String playbackId = versionRepository.findById(versionId).orElseThrow().getMuxPlaybackId();
        assertEquals(playbackId, data.path("playbackId").asString());

        // Verify bằng public key thật, không phải so chuỗi: vé phải ràng đúng playbackId này.
        var claims = io.jsonwebtoken.Jwts.parser()
                .verifyWith(tokenIssuer.getPublicKey())
                .build()
                .parseSignedClaims(data.path("token").asString());
        assertEquals(playbackId, claims.getPayload().getSubject());
        assertTrue(claims.getPayload().getAudience().contains("v"));
    }

    @Test
    void noTicketIsIssuedWhileTheVideoIsStillProcessing() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("early");
        addMember(workspace, editor);
        String versionId = uploadVideoUntilProcessing(editor, workspace, "early.mp4");

        mockMvc.perform(get("/api/v1/review/versions/" + versionId + "/playback")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1152));
    }

    @Test
    void aForeignVersionLooksExactlyLikeAVersionThatNeverExisted() throws Exception {
        Workspace theirs = newWorkspace();
        User them = newUser("them");
        addMember(theirs, them);
        User outsider = newUser("outsider");
        newWorkspaceFor(outsider);
        String theirVersionId = uploadVideoUntilProcessing(them, theirs, "private.mp4");

        String realButForeign = mockMvc.perform(get("/api/v1/review/versions/" + theirVersionId + "/playback")
                        .with(csrf())
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();

        String pureFiction = mockMvc.perform(get("/api/v1/review/versions/" + UUID.randomUUID() + "/playback")
                        .with(csrf())
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();

        assertEquals(realButForeign, pureFiction);
    }

    private void newWorkspaceFor(User user) {
        addMember(newWorkspace(), user);
    }
}
