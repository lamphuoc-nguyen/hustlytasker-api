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
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.review.scheduler.ReviewUploadJanitor;
import xyz.hustlytasker.review.media.FakeMuxService;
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

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F06 F1/F2 — hai người dọn dẹp.
 *
 * <p>Cả hai đều là về THỜI GIAN, nên đồng hồ phải tiêm được ({@link Clock}, bài học F05 A9): dịch
 * đồng hồ tới 25 giờ sau thay vì {@code Thread.sleep(25h)}. Không có cách nào khác để test một cửa sổ
 * 24 giờ trong một bộ test chạy 20 giây.
 *
 * <p>Điều đáng test nhất ở đây không phải "hàng có chuyển sang FAILED không" mà là <b>multipart trên
 * R2 có được huỷ không</b> — đó là phần tính tiền hằng tháng nếu bỏ quên, và là phần một bài test cẩu
 * thả sẽ không bao giờ chạm tới.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewUploadJanitorIntegrationTest {

    /**
     * Mốc đứng yên của test, lấy từ đồng hồ thật lúc bắt đầu thay vì một hằng viết cứng.
     *
     * <p><b>Lý do (phát hiện 2026-08-24):</b> {@code Clock} tiêm được chỉ điều khiển code CỦA TA.
     * {@code ReviewVersion.updatedAt} lại do JPA auditing ghi ({@code @LastModifiedDate}), và auditing
     * dùng {@code DateTimeProvider} riêng của Spring Data — nó đọc đồng hồ HỆ THỐNG, không đọc bean
     * {@code Clock}. Janitor F2 so {@code updatedAt} với một mốc tính từ {@code Clock}, nên hai đồng
     * hồ đó phải nằm cùng một vùng thời gian thì test mới có nghĩa. Neo vào giờ thật là cách rẻ nhất
     * để đảm bảo điều đó mà không phải đổi cấu hình auditing toàn cục (việc sẽ chạm tới F01-F05).
     */
    private LocalDateTime fixedNow;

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

    @MockitoBean
    private Clock clock;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private UploadSessionRepository uploadSessionRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewUploadJanitor janitor;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private FakeMuxService fakeMuxService;

    @BeforeEach
    void setUp() {
        fakeR2Storage.reset();
        fakeMuxService.reset();
        fixedNow = LocalDateTime.now();
        freezeAt(fixedNow);
    }

    private void freezeAt(LocalDateTime moment) {
        when(clock.instant()).thenReturn(moment.atZone(ZoneId.systemDefault()).toInstant());
        when(clock.getZone()).thenReturn(ZoneId.systemDefault());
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

    /** Mở một phiên upload nhiều part (multipart thật trên R2) rồi bỏ đó — đúng như người dùng đóng tab. */
    private JsonNode openAbandonedMultipartUpload(User editor, Workspace workspace) throws Exception {
        // Editor scope: an editor (MEMBER) can't upload at the workspace root; this upload mechanic is role-agnostic,
        // so the uploader is a workspace ADMIN.
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        MvcResult result = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "fileName", "abandoned.mp4",
                                "mimeType", "video/mp4",
                                "sizeBytes", 40L * 1024 * 1024))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    // ---- F1: phiên quá hạn --------------------------------------------------------------------

    @Test
    void anAbandonedUploadIsCleanedUpOnceItsWindowHasPassed() throws Exception {
        User editor = newUser("janitor");
        JsonNode upload = openAbandonedMultipartUpload(editor, newWorkspace());
        String versionId = upload.path("versionId").asString();
        var session = uploadSessionRepository.findByVersionId(versionId).orElseThrow();

        // Trong hạn: janitor phải để yên. Đây là nửa hay bị bỏ quên của một test cửa sổ thời gian —
        // không có nó, một janitor dọn nhầm MỌI phiên vẫn xanh.
        freezeAt(fixedNow.plusHours(23));
        janitor.expireInflightUploads();
        assertEquals(ReviewPipelineStatus.UPLOADING,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
        assertNull(uploadSessionRepository.findById(session.getId()).orElseThrow().getAbortedAt());

        // Quá hạn 24h: dọn.
        freezeAt(fixedNow.plusHours(25));
        janitor.expireInflightUploads();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.FAILED, version.getPipelineStatus());
        assertNotNull(uploadSessionRepository.findById(session.getId()).orElseThrow().getAbortedAt());
        // Phần tốn tiền: multipart treo trên R2 phải biến mất, không chỉ hàng dữ liệu đổi trạng thái.
        assertFalse(fakeR2Storage.hasOpenMultipart(session.getR2UploadId()));
    }

    @Test
    void aCompletedSessionIsNeverTouchedByTheJanitor() throws Exception {
        User editor = newUser("done");
        Workspace workspace = newWorkspace();
        // Editor scope: an editor (MEMBER) can't upload at the workspace root; this upload mechanic is role-agnostic,
        // so the uploader is a workspace ADMIN.
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        MvcResult initiated = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "fileName", "done.png",
                                "mimeType", "image/png",
                                // AF A1.1: complete so kích thước thật với số khai — khai đúng số byte sẽ PUT lên R2 giả.
                                "sizeBytes", 32L))))
                .andExpect(status().isCreated()).andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();

        byte[] png = new byte[32];
        png[0] = (byte) 0x89; png[1] = 0x50; png[2] = 0x4E; png[3] = 0x47;
        fakeR2Storage.putForTest(versionRepository.findById(versionId).orElseThrow().getR2Key(), png, "image/png");

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk());

        // Rất lâu sau, janitor chạy: một ảnh đã READY không được phép bị đánh FAILED chỉ vì phiên
        // upload của nó đã cũ.
        freezeAt(fixedNow.plusHours(72));
        janitor.expireInflightUploads();

        assertEquals(ReviewPipelineStatus.READY,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
    }

    // ---- F2: version kẹt ở UPLOADED --------------------------------------------------------------

    @Test
    void aVersionStuckInUploadedIsEventuallyFailed() throws Exception {
        // Đây là mẻ lưới hứng những gì lọt qua edge2: complete đã claim sang UPLOADED rồi process bị
        // kill trước khi kịp driveCompletion. Không có ai gọi lại được, nên chỉ janitor mới dọn được.
        User editor = newUser("stuck");
        JsonNode upload = openAbandonedMultipartUpload(editor, newWorkspace());
        String versionId = upload.path("versionId").asString();
        assertEquals(1, versionRepository.casClaimUploaded(versionId));

        // Chưa quá ngưỡng (60 phút mặc định) — để yên.
        freezeAt(fixedNow.plusMinutes(30));
        janitor.reconcileStuckUploadedVersions();
        assertEquals(ReviewPipelineStatus.UPLOADED,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());

        freezeAt(fixedNow.plusMinutes(90));
        janitor.reconcileStuckUploadedVersions();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.FAILED, version.getPipelineStatus());
        assertNotNull(version.getErrorMessage());
    }

    @Test
    void aReadyVersionIsNeverDowngradedToFailed() throws Exception {
        // casFailed loại trừ READY/FAILED trong chính câu WHERE. Nếu điều kiện đó biến mất, một
        // webhook đến muộn hoặc một lượt janitor lỡ tay sẽ đánh hỏng một video đang xem được.
        User editor = newUser("ready-safe");
        JsonNode upload = openAbandonedMultipartUpload(editor, newWorkspace());
        String versionId = upload.path("versionId").asString();
        versionRepository.casClaimUploaded(versionId);
        versionRepository.casImageReady(versionId,
                ReviewState.AWAITING_REVIEW, fixedNow, fixedNow);

        assertEquals(0, versionRepository.casFailed(versionId, "không được phép", fixedNow));
        assertEquals(ReviewPipelineStatus.READY,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
    }

    // ---- F3: version kẹt ở PROCESSING vì webhook lạc mất ---------------------------------------
    //
    // Trước 2026-08-25 webhook là ĐƯỜNG SỐNG DUY NHẤT ra khỏi PROCESSING. Không tới thì version nằm
    // đó vĩnh viễn: không timeout, không FAILED, không một dòng log — người up nhìn thấy "đang xử
    // lý" mãi mãi. Bốn test dưới đây là toàn bộ lý do F3 tồn tại.

    /** Đưa một version tới đúng chỗ webhook lẽ ra phải tới: PROCESSING, đã có muxAssetId thật của fake. */
    private String versionWaitingOnMux(String prefix) throws Exception {
        User editor = newUser(prefix);
        JsonNode upload = openAbandonedMultipartUpload(editor, newWorkspace());
        String versionId = upload.path("versionId").asString();
        versionRepository.casClaimUploaded(versionId);
        versionRepository.casStartProcessing(versionId, fixedNow);
        String muxAssetId = fakeMuxService.createAssetFromUrl("https://r2.example/" + versionId, versionId);
        assertEquals(1, versionRepository.attachMuxAsset(versionId, muxAssetId));
        return versionId;
    }

    @Test
    void aVersionWhoseReadyWebhookNeverArrivedIsRecoveredByAskingMux() throws Exception {
        String versionId = versionWaitingOnMux("lost-ready");

        // Chưa quá ngưỡng (15 phút mặc định) — chưa nghi ngờ gì, để yên.
        freezeAt(fixedNow.plusMinutes(5));
        janitor.reconcileStuckProcessingVersions();
        assertEquals(ReviewPipelineStatus.PROCESSING,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());

        // Quá ngưỡng: janitor tự hỏi Mux, thấy ready, và áp dụng y hệt đường webhook.
        freezeAt(fixedNow.plusMinutes(20));
        janitor.reconcileStuckProcessingVersions();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.READY, version.getPipelineStatus());
        assertEquals(ReviewState.AWAITING_REVIEW, version.getReviewState());
        assertNotNull(version.getMuxPlaybackId());
        assertNotNull(version.getReadyAt());
        // Dùng CHUNG applyReady với webhook, nên metadata phải đầy đủ y như nhau — kể cả codec, thứ
        // chỉ có được nhờ một lời gọi input-info riêng.
        assertEquals("h264", version.getVideoCodec());
    }

    @Test
    void aVersionWhoseErroredWebhookNeverArrivedIsFailedWithMuxsOwnReason() throws Exception {
        String versionId = versionWaitingOnMux("lost-errored");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        fakeMuxService.markErrored(muxAssetId, "Input file is corrupted");

        freezeAt(fixedNow.plusMinutes(20));
        janitor.reconcileStuckProcessingVersions();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.FAILED, version.getPipelineStatus());
        // Lý do phải là của Mux, không phải câu mặc định của ta — người up cần biết vì sao hỏng.
        assertEquals("Input file is corrupted", version.getErrorMessage());
    }

    @Test
    void aVideoMuxIsStillWorkingOnIsLeftAlone() throws Exception {
        // Đây là khác biệt quan trọng nhất giữa F3 và F2: F2 đánh FAILED khi hết giờ, F3 thì KHÔNG.
        // Video 2 tiếng nén lâu hơn ngưỡng là chuyện bình thường; đánh FAILED ở đây là giết một video
        // hoàn toàn khoẻ mạnh. Ngưỡng của F3 nghĩa là "nghi webhook lạc", không phải "coi như hỏng".
        String versionId = versionWaitingOnMux("still-encoding");
        String muxAssetId = versionRepository.findById(versionId).orElseThrow().getMuxAssetId();
        fakeMuxService.markPreparing(muxAssetId);

        freezeAt(fixedNow.plusMinutes(600));
        janitor.reconcileStuckProcessingVersions();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.PROCESSING, version.getPipelineStatus());
        assertNull(version.getErrorMessage());
    }

    @Test
    void reconcilingAVersionWhoseWebhookAlreadyLandedChangesNothing() throws Exception {
        // Hai đường cùng chạy là chuyện bình thường (webhook tới đúng lúc cron đang quét). casMuxReady
        // loại trừ mọi trạng thái ngoài PROCESSING, nên đường tới sau phải là no-op — KHÔNG được ghi
        // đè readyAt hay bắn thêm một thông báo thứ hai cho người up.
        String versionId = versionWaitingOnMux("already-done");
        freezeAt(fixedNow.plusMinutes(20));
        janitor.reconcileStuckProcessingVersions();
        LocalDateTime firstReadyAt = versionRepository.findById(versionId).orElseThrow().getReadyAt();

        freezeAt(fixedNow.plusMinutes(40));
        janitor.reconcileStuckProcessingVersions();

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.READY, version.getPipelineStatus());
        assertEquals(firstReadyAt, version.getReadyAt());
    }

    // ---- OC C1 (N51 · Q-OC-9 = 7 ngày): version FAILED không chiếm hạn mức, janitor dọn sau 7 ngày ---------------

    private static final long SIZE = 40L * 1024 * 1024;

    /** Initiate vào workspace mà editor đã là thành viên; {@code assetId != null} ⇒ version mới của asset đó. */
    private JsonNode initiate(User editor, Workspace workspace, String assetId) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of(
                "workspaceId", workspace.getId(), "fileName", "cut.mp4", "mimeType", "video/mp4", "sizeBytes", SIZE));
        if (assetId != null) {
            body.put("assetId", assetId);
        }
        MvcResult result = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private ReviewFolder folderOf(String assetId) {
        return folderRepository.findById(assetRepository.findById(assetId).orElseThrow().getFolderId()).orElseThrow();
    }

    @Test
    void aFailedVersionNoLongerCountsTowardStorageUsage() throws Exception {
        User editor = newUser("failed-quota");
        Workspace workspace = newWorkspace();
        String versionId = openAbandonedMultipartUpload(editor, workspace).path("versionId").asString();
        // UPLOADING vẫn tính — "đặt chỗ" đúng thiết kế F17 E.
        assertEquals(SIZE, versionRepository.sumLiveBytesByWorkspaceIds(List.of(workspace.getId())));

        versionRepository.casFailed(versionId, "hỏng", fixedNow);

        assertEquals(0L, versionRepository.sumLiveBytesByWorkspaceIds(List.of(workspace.getId())));
    }

    @Test
    void aFailedSoleVersionIsTrashedWithItsAssetAndObjectAfterSevenDays() throws Exception {
        User editor = newUser("failed-sole");
        Workspace workspace = newWorkspace();
        JsonNode upload = openAbandonedMultipartUpload(editor, workspace);
        String versionId = upload.path("versionId").asString();
        String assetId = upload.path("assetId").asString();
        String r2Key = versionRepository.findById(versionId).orElseThrow().getR2Key();
        // Nhánh magic-bytes sai / Mux errored: object còn nằm trên R2 sau khi FAILED.
        fakeR2Storage.putForTest(r2Key, new byte[16], "video/mp4");
        ReviewFolder before = folderOf(assetId);
        assertEquals(1, before.getItemCount());
        assertEquals(SIZE, before.getTotalSizeBytes());
        versionRepository.casFailed(versionId, "hỏng", fixedNow);

        // Chưa đủ 7 ngày — khách còn thấy bản hỏng để up lại.
        freezeAt(fixedNow.plusDays(6));
        janitor.trashExpiredFailedVersions();
        assertNull(versionRepository.findById(versionId).orElseThrow().getDeletedAt());
        assertTrue(fakeR2Storage.exists(r2Key));

        freezeAt(fixedNow.plusDays(8));
        janitor.trashExpiredFailedVersions();

        assertNotNull(versionRepository.findById(versionId).orElseThrow().getDeletedAt());
        // Version duy nhất ⇒ asset đi theo, không để lại asset rỗng (khuôn RV H4).
        ReviewAsset asset = assetRepository.findById(assetId).orElseThrow();
        assertNotNull(asset.getDeletedAt());
        ReviewFolder after = folderOf(assetId);
        assertEquals(0, after.getItemCount());
        assertEquals(0L, after.getTotalSizeBytes());
        assertFalse(fakeR2Storage.exists(r2Key));

        // Lượt sau không làm gì thêm — counter không bị trừ lần hai.
        freezeAt(fixedNow.plusDays(9));
        janitor.trashExpiredFailedVersions();
        assertEquals(0, folderOf(assetId).getItemCount());
        assertEquals(0L, folderOf(assetId).getTotalSizeBytes());
    }

    @Test
    void theSevenDaysCountFromTheFailureNotFromTheUpload() throws Exception {
        // casFailed là UPDATE JPQL — auditing không chạm updatedAt. Không ghi mốc lúc FAILED thì version tạo từ 10 ngày
        // trước vừa hỏng hôm nay sẽ bị dọn ngay lượt đầu, khách không kịp thấy.
        User editor = newUser("failed-late");
        Workspace workspace = newWorkspace();
        String versionId = openAbandonedMultipartUpload(editor, workspace).path("versionId").asString();

        freezeAt(fixedNow.plusDays(10));
        versionRepository.casFailed(versionId, "hỏng muộn", fixedNow.plusDays(10));

        freezeAt(fixedNow.plusDays(12));
        janitor.trashExpiredFailedVersions();

        assertNull(versionRepository.findById(versionId).orElseThrow().getDeletedAt());
    }

    @Test
    void onlyTheFailedVersionIsTrashedWhenTheAssetStillHasALiveVersion() throws Exception {
        User editor = newUser("failed-sibling");
        Workspace workspace = newWorkspace();
        JsonNode first = openAbandonedMultipartUpload(editor, workspace);
        String readyId = first.path("versionId").asString();
        String assetId = first.path("assetId").asString();
        versionRepository.casClaimUploaded(readyId);
        versionRepository.casImageReady(readyId, ReviewState.AWAITING_REVIEW, fixedNow, fixedNow);
        assetRepository.setCurrentVersion(assetId, readyId);

        String failedId = initiate(editor, workspace, assetId).path("versionId").asString();
        assertEquals(2 * SIZE, folderOf(assetId).getTotalSizeBytes());
        versionRepository.casFailed(failedId, "hỏng", fixedNow);

        freezeAt(fixedNow.plusDays(8));
        janitor.trashExpiredFailedVersions();

        assertNotNull(versionRepository.findById(failedId).orElseThrow().getDeletedAt());
        assertNull(versionRepository.findById(readyId).orElseThrow().getDeletedAt());
        ReviewAsset asset = assetRepository.findById(assetId).orElseThrow();
        assertNull(asset.getDeletedAt());
        assertEquals(readyId, asset.getCurrentVersionId());
        ReviewFolder folder = folderOf(assetId);
        assertEquals(1, folder.getItemCount());
        assertEquals(SIZE, folder.getTotalSizeBytes());
        // READY cũ bao nhiêu ngày cũng không bao giờ là ứng viên.
        assertEquals(ReviewPipelineStatus.READY, versionRepository.findById(readyId).orElseThrow().getPipelineStatus());
    }

    // ---- OC C3 (N34(1) + N40(7b)): phiên hết hạn trả counter, không để lại asset rỗng, không trừ lần hai ---------

    @Test
    void anExpiredUploadGivesBackTheFolderCountersExactlyOnce() throws Exception {
        User editor = newUser("c3expire");
        Workspace workspace = newWorkspace();
        JsonNode upload = openAbandonedMultipartUpload(editor, workspace);
        String assetId = upload.path("assetId").asString();
        String versionId = upload.path("versionId").asString();
        assertEquals(1, folderOf(assetId).getItemCount());

        freezeAt(fixedNow.plusHours(25));
        janitor.expireInflightUploads();

        assertEquals(ReviewPipelineStatus.FAILED, versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
        assertNotNull(versionRepository.findById(versionId).orElseThrow().getDeletedAt());
        assertNotNull(assetRepository.findById(assetId).orElseThrow().getDeletedAt());
        assertEquals(0, folderOf(assetId).getItemCount());
        assertEquals(0L, folderOf(assetId).getTotalSizeBytes());

        // 7 ngày sau, sweep C1 KHÔNG được trừ lần nữa (trước khi dùng chung logic, counter sẽ về -1).
        freezeAt(fixedNow.plusDays(9));
        janitor.trashExpiredFailedVersions();
        assertEquals(0, folderOf(assetId).getItemCount());
        assertEquals(0L, folderOf(assetId).getTotalSizeBytes());
    }

    @Test
    void anExpiredSinglePartUploadAlsoLosesItsObject() throws Exception {
        // Single-part: trình duyệt có thể đã PUT xong mà không gọi complete. Trước C3 janitor chỉ abort multipart ⇒ object nằm lại.
        User editor = newUser("c3single");
        Workspace workspace = newWorkspace();
        // Editor scope: an editor (MEMBER) can't upload at the workspace root; this upload mechanic is role-agnostic,
        // so the uploader is a workspace ADMIN.
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        MvcResult result = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(), "fileName", "small.png",
                                "mimeType", "image/png", "sizeBytes", 32L))))
                .andExpect(status().isCreated()).andReturn();
        String versionId = objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("versionId").asString();
        String r2Key = versionRepository.findById(versionId).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(r2Key, new byte[32], "image/png");

        freezeAt(fixedNow.plusHours(25));
        janitor.expireInflightUploads();

        assertFalse(fakeR2Storage.exists(r2Key));
    }
}
