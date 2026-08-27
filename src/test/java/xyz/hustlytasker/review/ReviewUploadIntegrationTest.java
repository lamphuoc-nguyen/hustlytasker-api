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
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.review.util.ReviewFolderPathResolver;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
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

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F06 Giai đoạn C + D qua HTTP thật, Postgres/Redis thật (Testcontainers), R2 giả
 * ({@code app.review.mock=true} ở profile local — quyết định A12).
 *
 * <p>Nửa Mux (webhook, phát vé) nằm ở {@link ReviewPipelineIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewUploadIntegrationTest {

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
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private UploadSessionRepository uploadSessionRepository;
    @Autowired private FakeR2Storage fakeR2Storage;

    @BeforeEach
    void resetFakeStorage() {
        fakeR2Storage.reset();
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

    private Workspace newWorkspace(WorkspaceStatus status) {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(status).marketplaceOpen(true).build());
    }

    private void addMember(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }

    private Map<String, Object> initiateBody(Workspace workspace, String fileName, String mimeType, long sizeBytes) {
        return Map.of(
                "workspaceId", workspace.getId(),
                "fileName", fileName,
                "mimeType", mimeType,
                "sizeBytes", sizeBytes);
    }

    private JsonNode initiate(User user, Map<String, Object> body, String idempotencyKey) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    /** Giả lập trình duyệt đã PUT xong file lên R2 bằng presigned URL. */
    private void browserUploads(String versionId, byte[] content) {
        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), content, version.getMimeType());
    }

    private static byte[] mp4Bytes() {
        byte[] head = new byte[64];
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, head, 4, 4);
        System.arraycopy("isom".getBytes(StandardCharsets.US_ASCII), 0, head, 8, 4);
        return head;
    }

    private static byte[] pngBytes() {
        byte[] head = new byte[64];
        head[0] = (byte) 0x89;
        head[1] = 0x50;
        head[2] = 0x4E;
        head[3] = 0x47;
        return head;
    }

    // ---- C1 ------------------------------------------------------------------------------------

    @Test
    void initiateCreatesTheWholeChainAndHandsBackPresignedUrls() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("c1");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        JsonNode data = initiate(editor, initiateBody(workspace, "final_cut.mp4", "video/mp4", 1024L),
                UUID.randomUUID().toString());

        assertNotNull(data.path("assetId").asString());
        assertEquals(1, data.path("versionNumber").asInt());
        assertEquals(1, data.path("partsTotal").asInt());
        assertEquals(1, data.path("parts").size());
        assertTrue(data.path("parts").get(0).path("url").asString().startsWith("http"));

        ReviewVersion version = versionRepository.findById(data.path("versionId").asString()).orElseThrow();
        assertEquals(ReviewPipelineStatus.UPLOADING, version.getPipelineStatus());
        assertEquals(ReviewState.DRAFT, version.getReviewState());
        // r2Key phải chứa versionId: hai version của cùng một file không bao giờ được đè lên nhau.
        assertTrue(version.getR2Key().contains(version.getId()));
        assertTrue(version.getR2Key().startsWith("reviews/" + workspace.getId() + "/"));
    }

    @Test
    void rootFolderSystemKeyCarriesTheWorkspaceIdSoASecondWorkspaceCanAlsoHaveOne() throws Exception {
        // ReviewFolder_systemKey_key là UNIQUE TOÀN CỤC. Nếu systemKey không nhúng workspaceId thì
        // workspace đầu tiên chạy tốt và workspace thứ hai vỡ bằng constraint violation lúc runtime.
        Workspace first = newWorkspace(WorkspaceStatus.ACTIVE);
        Workspace second = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("root");
        addMember(first, editor, WorkspaceRole.MEMBER);
        addMember(second, editor, WorkspaceRole.MEMBER);

        initiate(editor, initiateBody(first, "a.mp4", "video/mp4", 1024L), UUID.randomUUID().toString());
        initiate(editor, initiateBody(second, "a.mp4", "video/mp4", 1024L), UUID.randomUUID().toString());

        ReviewFolder firstRoot = folderRepository
                .findBySystemKey(ReviewFolderPathResolver.rootSystemKey(first.getId())).orElseThrow();
        ReviewFolder secondRoot = folderRepository
                .findBySystemKey(ReviewFolderPathResolver.rootSystemKey(second.getId())).orElseThrow();

        assertNotEquals(firstRoot.getId(), secondRoot.getId());
        assertEquals(0, firstRoot.getDepth());
        assertEquals("/", firstRoot.getPath());
    }

    @Test
    void uploadingTheSameFileNameAgainBecomesVersionTwoOfTheSameAsset() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("v2");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        JsonNode first = initiate(editor, initiateBody(workspace, "cut.mp4", "video/mp4", 1024L),
                UUID.randomUUID().toString());
        JsonNode second = initiate(editor, initiateBody(workspace, "cut.mp4", "video/mp4", 2048L),
                UUID.randomUUID().toString());

        // Cùng asset, số version tăng dần — đó chính là ngữ nghĩa của unique index
        // review_asset_name_per_folder, không phải một lỗi trùng tên.
        assertEquals(first.path("assetId").asString(), second.path("assetId").asString());
        assertEquals(1, first.path("versionNumber").asInt());
        assertEquals(2, second.path("versionNumber").asInt());
    }

    @Test
    void folderCountersFollowAssetsNotVersions() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("counter");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        initiate(editor, initiateBody(workspace, "one.mp4", "video/mp4", 1000L), UUID.randomUUID().toString());
        initiate(editor, initiateBody(workspace, "one.mp4", "video/mp4", 2000L), UUID.randomUUID().toString());
        initiate(editor, initiateBody(workspace, "two.mp4", "video/mp4", 3000L), UUID.randomUUID().toString());

        ReviewFolder root = folderRepository
                .findBySystemKey(ReviewFolderPathResolver.rootSystemKey(workspace.getId())).orElseThrow();

        // 2 asset (one.mp4, two.mp4) nhưng 3 version — itemCount đếm mục trong folder, totalSizeBytes
        // đếm chỗ thật sự chiếm trên R2, và mọi version đều chiếm chỗ.
        assertEquals(2, root.getItemCount());
        assertEquals(6000L, root.getTotalSizeBytes());
    }

    @Test
    void initiateWithoutIdempotencyKeyIsRejected() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("nokey");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                initiateBody(workspace, "x.mp4", "video/mp4", 1024L))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1154));
    }

    @Test
    void reusingTheIdempotencyKeyResignsTheSameSessionInsteadOfOpeningANewOne() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("idem");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        String key = UUID.randomUUID().toString();

        JsonNode first = initiate(editor, initiateBody(workspace, "retry.mp4", "video/mp4", 1024L), key);
        JsonNode again = initiate(editor, initiateBody(workspace, "retry.mp4", "video/mp4", 1024L), key);

        // Đây là đường phục hồi khi presigned URL hết hạn giữa chừng: client gửi lại đúng key và
        // nhận url mới cho ĐÚNG phiên cũ — không tạo thêm version rác.
        assertEquals(first.path("uploadSessionId").asString(), again.path("uploadSessionId").asString());
        assertEquals(first.path("versionId").asString(), again.path("versionId").asString());
        assertTrue(again.path("reused").asBoolean());
    }

    @Test
    void twoUsersMayUseTheSameIdempotencyKeyWithoutCollidingWithEachOther() throws Exception {
        // Cột idempotencyKey là UNIQUE TOÀN CỤC. Nếu lưu thô chuỗi client gửi lên, người thứ hai sẽ
        // nhận về phiên (và presigned URL) của người thứ nhất — tức là ghi đè lên file người khác.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User alice = newUser("alice");
        User bob = newUser("bob");
        addMember(workspace, alice, WorkspaceRole.MEMBER);
        addMember(workspace, bob, WorkspaceRole.MEMBER);
        String sharedKey = "upload-1";

        JsonNode aliceUpload = initiate(alice, initiateBody(workspace, "alice.mp4", "video/mp4", 1024L), sharedKey);
        JsonNode bobUpload = initiate(bob, initiateBody(workspace, "bob.mp4", "video/mp4", 1024L), sharedKey);

        assertNotEquals(aliceUpload.path("uploadSessionId").asString(), bobUpload.path("uploadSessionId").asString());
        assertNotEquals(aliceUpload.path("versionId").asString(), bobUpload.path("versionId").asString());
    }

    @Test
    void aFileThatIsNotVideoOrImageIsRejectedBeforeAnythingIsCreated() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("mime");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                initiateBody(workspace, "notes.pdf", "application/pdf", 1024L))))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(1149));
    }

    @Test
    void aSoftDeletedWorkspaceCannotReceiveUploads() throws Exception {
        // verifyAccess chỉ đọc WorkspaceMember, không bao giờ load Workspace — nên nếu thiếu guard
        // ACTIVE thì workspace trong thùng rác vẫn nhận được upload. Đúng lỗ hổng F04-8/F05 B2.
        Workspace workspace = newWorkspace(WorkspaceStatus.SOFT_DELETED);
        User editor = newUser("deleted");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                initiateBody(workspace, "x.mp4", "video/mp4", 1024L))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));
    }

    // ---- C2: bàn giao task ----------------------------------------------------------------------

    @Test
    void onlyTheAssigneeMayHandOverWorkForATask() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User assignee = newUser("assignee");
        User outsider = newUser("outsider");
        addMember(workspace, assignee, WorkspaceRole.MEMBER);
        addMember(workspace, outsider, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder()
                .title("Dựng video").workspaceId(workspace.getId()).profileId(workspace.getProfileId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(assignee.getId())
                .isArchived(false).version(0).build());

        Map<String, Object> body = Map.of(
                "workspaceId", workspace.getId(),
                "taskId", task.getId(),
                "fileName", "handoff.mp4",
                "mimeType", "video/mp4",
                "sizeBytes", 1024L);

        mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(outsider))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1153));

        mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(assignee))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());

        // Asset của task nằm trong folder con /Tasks/{taskId}, không nằm ở root (quyết định A13).
        ReviewFolder taskFolder = folderRepository
                .findBySystemKey(ReviewFolderPathResolver.rootSystemKey(workspace.getId()))
                .flatMap(root -> folderRepository.findByWorkspaceIdAndParentIdAndNameAndDeletedAtIsNull(
                        workspace.getId(), root.getId(), task.getId()))
                .orElseThrow();
        assertEquals(ReviewFolderPathResolver.taskFolderPath(task.getId()), taskFolder.getPath());
        assertEquals(1, taskFolder.getDepth());
        assertEquals(task.getId(), taskFolder.getTaskId());
    }

    @Test
    void handoffToANonExistentTaskLooksExactlyLikeHandoffToSomeoneElsesTask() throws Exception {
        // Hai lý do từ chối phải trả về CÙNG một response, nếu không endpoint thành máy dò taskId.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        Workspace foreign = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("probe");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task foreignTask = taskRepository.save(Task.builder()
                .title("Task nhà người ta").workspaceId(foreign.getId()).profileId(foreign.getProfileId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(editor.getId())
                .isArchived(false).version(0).build());

        String realButForeign = handoffResponseBody(editor, workspace, foreignTask.getId());
        String pureFiction = handoffResponseBody(editor, workspace, UUID.randomUUID().toString());

        assertEquals(realButForeign, pureFiction);
    }

    private String handoffResponseBody(User user, Workspace workspace, String taskId) throws Exception {
        return mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "taskId", taskId,
                                "fileName", "x.mp4",
                                "mimeType", "video/mp4",
                                "sizeBytes", 1024L))))
                .andReturn().getResponse().getContentAsString();
    }

    // ---- D1 / D2 / D3 ----------------------------------------------------------------------------

    @Test
    void anImageGoesStraightToReadyWithoutTouchingMux() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("image");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        JsonNode data = initiate(editor, initiateBody(workspace, "thumb.png", "image/png", 512L),
                UUID.randomUUID().toString());
        browserUploads(data.path("versionId").asString(), pngBytes());

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("READY"))
                .andExpect(jsonPath("$.data.reviewState").value("AWAITING_REVIEW"));

        ReviewVersion version = versionRepository.findById(data.path("versionId").asString()).orElseThrow();
        ReviewAsset asset = assetRepository.findById(version.getAssetId()).orElseThrow();
        assertEquals(version.getId(), asset.getCurrentVersionId());
        // A7: F06 cố ý KHÔNG tạo thumbnail cho ảnh — lỗ hổng đã biết, không phải bỏ sót.
        assertNull(version.getThumbnailKey());
        assertNull(version.getThumbTime());
        // Ảnh không đi qua Mux, nên không có asset/playback id nào cả.
        assertNull(version.getMuxAssetId());
    }

    @Test
    void completingTwiceOnlyWorksOnce() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("dup");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        JsonNode data = initiate(editor, initiateBody(workspace, "once.png", "image/png", 512L),
                UUID.randomUUID().toString());
        browserUploads(data.path("versionId").asString(), pngBytes());
        String completeUrl = "/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete";

        mockMvc.perform(post(completeUrl)
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk());

        // Lần thứ hai phải bị CAS chặn: "trạng thái đã đổi dưới chân bạn" chứ không phải im lặng
        // chạy lại toàn bộ driveCompletion.
        mockMvc.perform(post(completeUrl)
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1146));
    }

    @Test
    void whenR2FinalizeFailsTheVersionGoesBackToUploadingAndTheCallerGets502() throws Exception {
        // edge2 — transition dễ bỏ sót nhất của F06. completeUpload claim atomic TRƯỚC khi gọi R2;
        // nếu R2 lỗi mà state không quay về UPLOADING thì version kẹt vĩnh viễn: client mất quyền
        // thử lại (claim chỉ chạy từ UPLOADING) và không đường code nào finalize lại được.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("edge2");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        // 40MB với part 32MB ⇒ 2 part ⇒ đi đường multipart thật.
        JsonNode data = initiate(editor, initiateBody(workspace, "big.mp4", "video/mp4", 40L * 1024 * 1024),
                UUID.randomUUID().toString());
        assertEquals(2, data.path("partsTotal").asInt());
        String versionId = data.path("versionId").asString();
        browserUploads(versionId, mp4Bytes());

        // Kéo tấm thảm dưới chân: multipart bị đóng ở phía R2 trước khi complete tới nơi. Đây là hình
        // dạng thật của sự cố — R2 trả lỗi cho một uploadId không còn mở.
        var session = uploadSessionRepository.findByVersionId(versionId).orElseThrow();
        fakeR2Storage.abortMultipartUpload(session.getR2Key(), session.getR2UploadId());

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[{\"partNumber\":1,\"etag\":\"e1\"},{\"partNumber\":2,\"etag\":\"e2\"}]}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value(1150));

        assertEquals(ReviewPipelineStatus.UPLOADING,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
    }

    @Test
    void abortingLeavesTheVersionFailedAndRemovesTheObject() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("abort");
        addMember(workspace, editor, WorkspaceRole.MEMBER);

        JsonNode data = initiate(editor, initiateBody(workspace, "cancel.mp4", "video/mp4", 1024L),
                UUID.randomUUID().toString());
        String versionId = data.path("versionId").asString();
        browserUploads(versionId, mp4Bytes());
        String r2Key = versionRepository.findById(versionId).orElseThrow().getR2Key();

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/abort")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("FAILED"))
                .andExpect(jsonPath("$.data.abortedAt").isNotEmpty());

        // Bỏ sót bước này nghĩa là mỗi lần người dùng bấm huỷ lại để lại một file trả tiền hàng tháng.
        assertTrue(!fakeR2Storage.exists(r2Key));
    }

    // ---- IDOR ------------------------------------------------------------------------------------

    @Test
    void aForeignUploadSessionIsIndistinguishableFromOneThatNeverExisted() throws Exception {
        Workspace mine = newWorkspace(WorkspaceStatus.ACTIVE);
        Workspace theirs = newWorkspace(WorkspaceStatus.ACTIVE);
        User me = newUser("me");
        User them = newUser("them");
        addMember(mine, me, WorkspaceRole.MEMBER);
        addMember(theirs, them, WorkspaceRole.MEMBER);

        JsonNode theirUpload = initiate(them, initiateBody(theirs, "secret.mp4", "video/mp4", 1024L),
                UUID.randomUUID().toString());

        String realButForeign = mockMvc.perform(get("/api/v1/review/uploads/"
                        + theirUpload.path("uploadSessionId").asString())
                        .with(csrf())
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();

        String pureFiction = mockMvc.perform(get("/api/v1/review/uploads/" + UUID.randomUUID())
                        .with(csrf())
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();

        // Byte-identical: nếu khác nhau dù chỉ một mã lỗi, API trở thành máy dò uploadSessionId có thật.
        assertEquals(realButForeign, pureFiction);
    }

    @Test
    void aForeignSessionCannotBeCompletedOrAborted() throws Exception {
        Workspace mine = newWorkspace(WorkspaceStatus.ACTIVE);
        Workspace theirs = newWorkspace(WorkspaceStatus.ACTIVE);
        User me = newUser("me2");
        User them = newUser("them2");
        addMember(mine, me, WorkspaceRole.MEMBER);
        addMember(theirs, them, WorkspaceRole.MEMBER);

        JsonNode theirUpload = initiate(them, initiateBody(theirs, "secret2.mp4", "video/mp4", 1024L),
                UUID.randomUUID().toString());
        String sessionId = theirUpload.path("uploadSessionId").asString();

        mockMvc.perform(post("/api/v1/review/uploads/" + sessionId + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(me))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/review/uploads/" + sessionId + "/abort")
                        .with(csrf())
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isNotFound());

        // Và phiên của họ vẫn nguyên vẹn sau khi bị người lạ đụng vào.
        assertEquals(ReviewPipelineStatus.UPLOADING,
                versionRepository.findById(theirUpload.path("versionId").asString()).orElseThrow().getPipelineStatus());
    }
}
