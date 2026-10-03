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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    // Editor scope: an editor (WorkspaceRole.MEMBER) may upload / make folders only inside the Storage folders they can
    // open (tagged with one of their tasks or projects); at the root or anywhere else it's refused. The task handoff
    // (/review/task-upload/initiate) stays open to the task's assignee. Tests of role-agnostic upload mechanics upload to
    // the root or to untagged folders, so they upload as a workspace ADMIN; the ones about who may touch whose upload use
    // the handoff for the member's side.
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

    /** C2 — the task handoff: the only upload an editor (the task's assignee) still opens. */
    private JsonNode initiateHandoff(User user, Task task, Map<String, Object> body) throws Exception {
        Map<String, Object> withTask = new HashMap<>(body);
        withTask.put("taskId", task.getId());
        MvcResult result = mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(withTask)))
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
        addMember(workspace, editor, WorkspaceRole.ADMIN);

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
        addMember(first, editor, WorkspaceRole.ADMIN);
        addMember(second, editor, WorkspaceRole.ADMIN);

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
        addMember(workspace, editor, WorkspaceRole.ADMIN);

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
        addMember(workspace, editor, WorkspaceRole.ADMIN);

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
        addMember(workspace, editor, WorkspaceRole.ADMIN);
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
        addMember(workspace, alice, WorkspaceRole.ADMIN);
        addMember(workspace, bob, WorkspaceRole.ADMIN);
        String sharedKey = "upload-1";

        JsonNode aliceUpload = initiate(alice, initiateBody(workspace, "alice.mp4", "video/mp4", 1024L), sharedKey);
        JsonNode bobUpload = initiate(bob, initiateBody(workspace, "bob.mp4", "video/mp4", 1024L), sharedKey);

        assertNotEquals(aliceUpload.path("uploadSessionId").asString(), bobUpload.path("uploadSessionId").asString());
        assertNotEquals(aliceUpload.path("versionId").asString(), bobUpload.path("versionId").asString());
    }

    @Test
    void aFileThatIsNotVideoImageOrPdfIsRejectedBeforeAnythingIsCreated() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("mime");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                initiateBody(workspace, "notes.txt", "text/plain", 1024L))))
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

    /**
     * {@code RV-29} (N34 mục 2) — thư mục task được TẠO với tên = taskId dưới root nhưng được TRA theo cột {@code taskId}. Một
     * thư mục sống ở root mang đúng tên đó mà không gắn task (người dùng tự đặt, hoặc bản copy của thư mục task — copy không
     * mang {@code taskId}) làm lượt tạo va {@code review_folder_name_per_parent}, lượt tra lại theo taskId trượt ⇒ 400 chung
     * "Dữ liệu vi phạm ràng buộc" (GlobalExceptionHandler; N34 ghi nhầm là 500) cho MỌI lượt upload của task. Thư mục
     * task trong thùng rác thì KHÔNG va (index chỉ soi hàng sống). Tên chỉ để hiển thị ⇒ lấy tên kế tiếp " (2)" (khuôn Q-RV-13).
     */
    @Test
    void aTaskUploadStillFindsAHomeWhenALiveRootFolderAlreadyCarriesTheTaskIdAsItsName() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User assignee = newUser("assignee");
        addMember(workspace, assignee, WorkspaceRole.MEMBER);
        User admin = newUser("squatter_admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        Task task = newTask(workspace, assignee);
        // Editor scope: an editor can't make a folder at the root — the squatting folder is made by an admin.
        String squatter = createFolder(admin, workspace, task.getId());

        Map<String, Object> body = Map.of(
                "workspaceId", workspace.getId(),
                "taskId", task.getId(),
                "fileName", "squatted.mp4",
                "mimeType", "video/mp4",
                "sizeBytes", 1024L);
        for (int attempt = 0; attempt < 2; attempt++) {
            mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                            .with(csrf())
                            .header("Authorization", bearerFor(assignee))
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(body)))
                    .andExpect(status().isCreated());
        }

        ReviewFolder taskFolder = folderRepository
                .findFirstByWorkspaceIdAndTaskIdAndDeletedAtIsNullOrderByCreatedAtAsc(workspace.getId(), task.getId())
                .orElseThrow();
        assertEquals(false, squatter.equals(taskFolder.getId()), "thư mục người dùng không bị nhận làm thư mục task");
        assertEquals(task.getId() + " (2)", taskFolder.getName());
        assertEquals(ReviewFolderPathResolver.taskFolderPath(task.getId()), taskFolder.getPath());
        assertEquals(null, folderRepository.findById(squatter).orElseThrow().getTaskId());
        assertEquals(1L, folderRepository.findAll().stream().filter(f -> task.getId().equals(f.getTaskId())).count(),
                "lượt upload thứ hai dùng lại thư mục task, không đẻ thêm");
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

    /**
     * Thẻ Review video kẹt "Uploading…" (2026-09-12): endpoint từng lấy asset tạo gần nhất rồi version cao nhất của nó. Một
     * lượt upload bỏ dở trên file MỚI (nằm {@code UPLOADING} tới khi janitor F1 dọn) che mất video vừa nộp xong nếu video đó
     * rơi vào asset CŨ hơn cùng tên. Giờ trả version tạo gần nhất trên mọi asset của task.
     */
    @Test
    void theTaskReviewAssetIsTheNewestVersionAcrossTheTasksAssetsSoAnAbandonedUploadCannotHideANewerOne() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User assignee = newUser("latest");
        addMember(workspace, assignee, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, assignee);

        JsonNode firstCut = handoff(assignee, workspace, task, "cut.mp4");
        JsonNode abandoned = handoff(assignee, workspace, task, "other.mp4");
        // Lượt upload đang chạy trên file mới vẫn phải hiện ra — thẻ cần nó để báo "Uploading…".
        assertEquals(abandoned.path("versionId").asString(), taskReviewAsset(assignee, task).path("versionId").asString());

        JsonNode secondCut = handoff(assignee, workspace, task, "cut.mp4");
        assertEquals(firstCut.path("assetId").asString(), secondCut.path("assetId").asString());
        assertEquals(2, secondCut.path("versionNumber").asInt());
        String versionId = secondCut.path("versionId").asString();
        browserUploads(versionId, mp4Bytes());
        mockMvc.perform(post("/api/v1/review/uploads/" + secondCut.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(assignee))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"))
                .andExpect(status().isOk());

        JsonNode shown = taskReviewAsset(assignee, task);
        assertEquals(versionId, shown.path("versionId").asString());
        assertEquals(firstCut.path("assetId").asString(), shown.path("assetId").asString());
        assertEquals(2, shown.path("versionNumber").asInt());
        assertNotEquals("UPLOADING", shown.path("pipelineStatus").asString());
        assertEquals(true, shown.path("statusId").isNull(), "chưa ai đặt status cho asset");
        assertEquals(true, shown.hasNonNull("rowVersion"), "trang review cần rowVersion để CAS khi đổi status");
        assertEquals(ReviewPipelineStatus.UPLOADING,
                versionRepository.findById(abandoned.path("versionId").asString()).orElseThrow().getPipelineStatus(),
                "bản bỏ dở vẫn nằm đó — chỉ là không còn che bản mới");
    }

    private JsonNode handoff(User user, Workspace workspace, Task task, String fileName) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/review/task-upload/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "taskId", task.getId(),
                                "fileName", fileName,
                                "mimeType", "video/mp4",
                                // AF A1.1: complete so kích thước thật với số khai — khai đúng số byte browserUploads sẽ PUT.
                                "sizeBytes", (long) mp4Bytes().length))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    /**
     * VX-OUTPUTS-001 — một task có thể giao nhiều output rời (main video + hai opening clip). Mở đích danh một output phải ra
     * chính nó, không phải bản upload sau cùng của cả task — và assetId của task KHÁC thì không đọc được qua task này.
     */
    @Test
    void oneOutputOfATaskOpensThatOutputAndNotWhicheverWasUploadedLast() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User assignee = newUser("outputs");
        addMember(workspace, assignee, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, assignee);

        JsonNode mainVideo = handoff(assignee, workspace, task, "main-video.mp4");
        JsonNode openingClip = handoff(assignee, workspace, task, "opening-clip-a.mp4");
        assertNotEquals(mainVideo.path("assetId").asString(), openingClip.path("assetId").asString(),
                "tên khác nhau trên cùng task = hai output rời, không phải hai version");

        // Không nêu assetId: giữ nguyên luật cũ — bản nộp sau cùng của cả task.
        assertEquals(openingClip.path("assetId").asString(),
                taskReviewAsset(assignee, task).path("assetId").asString());

        JsonNode opened = taskReviewAsset(assignee, task, mainVideo.path("assetId").asString());
        assertEquals(mainVideo.path("assetId").asString(), opened.path("assetId").asString());
        assertEquals(mainVideo.path("versionId").asString(), opened.path("versionId").asString());

        // Asset của task khác ⇒ không khớp ⇒ null, giống task chưa nộp gì — không phải một đường đọc vòng qua guard.
        Task otherTask = newTask(workspace, assignee);
        JsonNode elsewhere = handoff(assignee, workspace, otherTask, "someone-elses.mp4");
        JsonNode refused = taskReviewAsset(assignee, task, elsewhere.path("assetId").asString());
        assertEquals(true, refused.isNull() || refused.isMissingNode(),
                "data rỗng — không có output nào của task này mang assetId đó");
    }

    private JsonNode taskReviewAsset(User user, Task task, String assetId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/review-asset")
                        .param("assetId", assetId)
                        .header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private JsonNode taskReviewAsset(User user, Task task) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/review-asset")
                        .header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    // ---- RV H2: đích upload (RV-15) + taskId của C1 (RV-27) -----------------------------------------

    @Test
    void droppingIntoAFolderCreatesTheAssetThereAndTheSameNameAgainBecomesVersionTwo() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("h2folder");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        String folderId = createFolder(editor, workspace, "Khách A");

        JsonNode first = initiate(editor, withField(initiateBody(workspace, "Logo.png", "image/png", 700L),
                "folderId", folderId), UUID.randomUUID().toString());
        JsonNode second = initiate(editor, withField(initiateBody(workspace, "logo.PNG", "image/png", 300L),
                "folderId", folderId), UUID.randomUUID().toString());

        assertEquals(first.path("assetId").asString(), second.path("assetId").asString(),
                "trùng tên (không phân biệt hoa thường) trong thư mục đích = version mới — luật F06");
        assertEquals(2, second.path("versionNumber").asInt());
        ReviewAsset asset = assetRepository.findById(first.path("assetId").asString()).orElseThrow();
        assertEquals(folderId, asset.getFolderId());
        assertEquals("Logo.png", asset.getName(), "Q-RV-15: tên asset giữ đuôi file");
        ReviewFolder folder = folderRepository.findById(folderId).orElseThrow();
        assertEquals(1, folder.getItemCount());
        assertEquals(1000L, folder.getTotalSizeBytes());
    }

    @Test
    void uploadingOntoAnAssetAddsAVersionWithoutLookingAtTheFileName() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("h2asset");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        String assetId = initiate(editor, initiateBody(workspace, "clip.mp4", "video/mp4", 1000L),
                UUID.randomUUID().toString()).path("assetId").asString();

        JsonNode second = initiate(editor, withField(initiateBody(workspace, "clip FINAL v3.mov", "video/quicktime", 2000L),
                "assetId", assetId), UUID.randomUUID().toString());

        assertEquals(assetId, second.path("assetId").asString());
        assertEquals(2, second.path("versionNumber").asInt());
        ReviewFolder root = folderRepository
                .findBySystemKey(ReviewFolderPathResolver.rootSystemKey(workspace.getId())).orElseThrow();
        assertTrue(assetRepository.findByFolderIdAndNameIgnoreCaseAndDeletedAtIsNull(root.getId(), "clip FINAL v3.mov").isEmpty(),
                "đích assetId không tra tên — không được đẻ asset mới theo tên file");
        assertEquals(1, root.getItemCount());
        assertEquals(3000L, root.getTotalSizeBytes());
    }

    @Test
    void anImageCannotBecomeAVersionOfAVideoAsset() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("h2kind");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        String assetId = initiate(editor, initiateBody(workspace, "cut.mp4", "video/mp4", 1000L),
                UUID.randomUUID().toString()).path("assetId").asString();

        expectInitiateError("/api/v1/review/uploads/initiate", editor,
                withField(initiateBody(workspace, "still.png", "image/png", 10L), "assetId", assetId), 409, 1328);

        assertEquals(1, versionRepository
                .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(workspace.getId(), assetId).size());
    }

    @Test
    void aTargetMustBeExactlyOneOnC1AndNeverComesWithATask() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("h2shape");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        String folderId = createFolder(editor, workspace, "F");
        String assetId = initiate(editor, initiateBody(workspace, "a.mp4", "video/mp4", 10L),
                UUID.randomUUID().toString()).path("assetId").asString();
        Task task = newTask(workspace, editor);
        Map<String, Object> base = initiateBody(workspace, "b.mp4", "video/mp4", 10L);

        expectInitiateError("/api/v1/review/uploads/initiate", editor,
                withField(withField(base, "folderId", folderId), "assetId", assetId), 400, 1327);
        expectInitiateError("/api/v1/review/uploads/initiate", editor,
                withField(withField(base, "folderId", folderId), "taskId", task.getId()), 400, 1327);
        // C2 là bàn giao task: đích của nó luôn là thư mục task, không nhận đích tường minh.
        expectInitiateError("/api/v1/review/task-upload/initiate", editor,
                withField(withField(base, "taskId", task.getId()), "assetId", assetId), 400, 1327);
    }

    @Test
    void aTargetFromAnotherWorkspaceIsIndistinguishableFromOneThatDoesNotExist() throws Exception {
        Workspace mine = newWorkspace(WorkspaceStatus.ACTIVE);
        Workspace theirs = newWorkspace(WorkspaceStatus.ACTIVE);
        User me = newUser("h2me");
        User them = newUser("h2them");
        addMember(mine, me, WorkspaceRole.ADMIN);
        addMember(theirs, them, WorkspaceRole.ADMIN);
        String theirFolder = createFolder(them, theirs, "Bí mật");
        String theirAsset = initiate(them, initiateBody(theirs, "secret.mp4", "video/mp4", 10L),
                UUID.randomUUID().toString()).path("assetId").asString();
        String url = "/api/v1/review/uploads/initiate";

        String foreignFolder = expectInitiateError(url, me,
                withField(initiateBody(mine, "x.mp4", "video/mp4", 10L), "folderId", theirFolder), 404, 1314);
        String fictionFolder = expectInitiateError(url, me,
                withField(initiateBody(mine, "x.mp4", "video/mp4", 10L), "folderId", UUID.randomUUID().toString()), 404, 1314);
        assertEquals(foreignFolder, fictionFolder);

        expectInitiateError(url, me, withField(initiateBody(mine, "x.mp4", "video/mp4", 10L), "assetId", theirAsset), 404, 1314);
        assertEquals(1, versionRepository
                .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(theirs.getId(), theirAsset).size(),
                "asset của workspace khác không được nhận version");
    }

    @Test
    void c1RejectsATaskIdThatIsNotATaskOfTheWorkspace() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        Workspace foreign = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("h2task");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        Task foreignTask = newTask(foreign, editor);
        String url = "/api/v1/review/uploads/initiate";

        String realButForeign = expectInitiateError(url, editor,
                withField(initiateBody(workspace, "x.mp4", "video/mp4", 10L), "taskId", foreignTask.getId()), 404, 1125);
        String pureFiction = expectInitiateError(url, editor,
                withField(initiateBody(workspace, "x.mp4", "video/mp4", 10L), "taskId", UUID.randomUUID().toString()), 404, 1125);
        assertEquals(realButForeign, pureFiction);
        assertTrue(folderRepository.findFirstByWorkspaceIdAndTaskIdAndDeletedAtIsNullOrderByCreatedAtAsc(
                workspace.getId(), foreignTask.getId()).isEmpty(), "RV-27: không dựng thư mục task cho một task lạ");

        Task own = newTask(workspace, editor);
        JsonNode ok = initiate(editor, withField(initiateBody(workspace, "ok.mp4", "video/mp4", 10L), "taskId", own.getId()),
                UUID.randomUUID().toString());
        assertEquals(own.getId(), assetRepository.findById(ok.path("assetId").asString()).orElseThrow().getTaskId());
    }

    @Test
    void folderBatchBuildsEveryPrefixOnceAndReusesLiveFoldersRegardlessOfCase() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("h2batch");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        String footage = createFolder(editor, workspace, "Footage");

        JsonNode data = folderBatch(editor, workspace,
                List.of("footage/Day 1/cam A", " footage / Day 1 /cam B ", "Stills", "STILLS"), 200).path("data");
        JsonNode map = data.path("map");

        assertEquals(footage, map.path("footage").asString(), "thư mục có sẵn khác hoa thường được DÙNG LẠI, không ' (2)'");
        assertEquals(4, data.path("created").asInt(), "Day 1, cam A, cam B, Stills — STILLS là cùng một thư mục");
        assertEquals(map.path("Stills").asString(), map.path("STILLS").asString());
        assertEquals(map.path("footage/Day 1/cam A").asString().isEmpty(), false);
        ReviewFolder camA = folderRepository.findById(map.path("footage/Day 1/cam A").asString()).orElseThrow();
        assertEquals(map.path("footage/Day 1").asString(), camA.getParentId());
        assertEquals(3, camA.getDepth());
        assertEquals("/Footage/Day 1/cam A", camA.getPath());
        assertEquals(map.path("footage/Day 1").asString(),
                folderRepository.findById(map.path("footage/Day 1/cam B").asString()).orElseThrow().getParentId(),
                "segment đã trim trỏ cùng cha");

        JsonNode again = folderBatch(editor, workspace, List.of("footage/Day 1/cam A"), 200).path("data");
        assertEquals(0, again.path("created").asInt(), "thả lại cùng thư mục không đẻ cây thứ hai");
        assertEquals(camA.getId(), again.path("map").path("footage/Day 1/cam A").asString());
    }

    @Test
    void folderBatchRejectsTooManyPathsTooDeepTreesAndBadSegmentsWithoutCreatingAnything() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("h2batchbad");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        List<String> tooManyPaths = IntStream.rangeClosed(1, 251).mapToObj(i -> "p" + i).toList();
        assertEquals(1329, folderBatch(editor, workspace, tooManyPaths, 400).path("code").asInt());
        // 126 đường dẫn nhưng 252 tiền tố — trần tính SAU khi thêm tiền tố.
        List<String> tooManyPrefixes = IntStream.rangeClosed(1, 126).mapToObj(i -> "x" + i + "/y").toList();
        assertEquals(1329, folderBatch(editor, workspace, tooManyPrefixes, 400).path("code").asInt());
        String tooDeep = IntStream.rangeClosed(1, 21).mapToObj(i -> "d" + i).collect(Collectors.joining("/"));
        assertEquals(1318, folderBatch(editor, workspace, List.of(tooDeep), 400).path("code").asInt());
        assertEquals(1315, folderBatch(editor, workspace, List.of("ok/" + "n".repeat(256)), 400).path("code").asInt());

        assertTrue(folderRepository.findBySystemKey(ReviewFolderPathResolver.rootSystemKey(workspace.getId()))
                .map(root -> folderRepository.findByWorkspaceIdAndParentIdAndDeletedAtIsNullOrderByNameAsc(
                        workspace.getId(), root.getId()).isEmpty())
                .orElse(true), "lượt bị từ chối không để lại thư mục nào");
    }

    private static Map<String, Object> withField(Map<String, Object> body, String key, Object value) {
        Map<String, Object> copy = new HashMap<>(body);
        copy.put(key, value);
        return copy;
    }

    private String createFolder(User user, Workspace workspace, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/review/folders")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspace.getId(), "name", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asString();
    }

    private Task newTask(Workspace workspace, User assignee) {
        return taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID()).workspaceId(workspace.getId()).profileId(workspace.getProfileId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(assignee.getId())
                .isArchived(false).version(0).build());
    }

    /** Trả nguyên body lỗi để test IDOR so byte-identical. */
    private String expectInitiateError(String url, User user, Map<String, Object> body, int httpStatus, int code)
            throws Exception {
        return mockMvc.perform(post(url)
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(code))
                .andReturn().getResponse().getContentAsString();
    }

    private JsonNode folderBatch(User user, Workspace workspace, List<String> paths, int httpStatus) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/review/folders/batch")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspace.getId(), "paths", paths))))
                .andExpect(status().is(httpStatus))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    // ---- D1 / D2 / D3 ----------------------------------------------------------------------------

    @Test
    void anImageGoesStraightToReadyWithoutTouchingMux() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("image");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        JsonNode data = initiate(editor, initiateBody(workspace, "thumb.png", "image/png", (long) pngBytes().length),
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
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        JsonNode data = initiate(editor, initiateBody(workspace, "once.png", "image/png", (long) pngBytes().length),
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
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        // 40MB với part 32MB ⇒ 2 part ⇒ đi đường multipart thật.
        JsonNode data = initiate(editor, initiateBody(workspace, "big.mp4", "video/mp4", 40L * 1024 * 1024),
                UUID.randomUUID().toString());
        assertEquals(2, data.path("partsTotal").asInt());
        String versionId = data.path("versionId").asString();
        // OC C2 (N50): KHÔNG browserUploads — part đã PUT nhưng multipart chưa ghép thì R2 thật chưa có object nào ở key.
        // Có object ở key nghĩa là lượt trước đã ghép xong, và từ C2 đó là đường thử lại hợp lệ (hai test ngay dưới).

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

    // ---- OC C2 (N50): multipart đã ghép ở lượt trước thì complete lại phải đi tiếp, không 502 mãi ------------------

    private static final long MULTIPART_SIZE = 40L * 1024 * 1024;

    /** Nội dung đúng {@code MULTIPART_SIZE} byte, đầu là mp4 thật để sniff magic-bytes của pipeline đi qua. */
    private static byte[] assembledMp4() {
        byte[] content = new byte[(int) MULTIPART_SIZE];
        byte[] head = mp4Bytes();
        System.arraycopy(head, 0, content, 0, head.length);
        return content;
    }

    /** Cùng công thức {@code ReviewUploadServiceImpl.finalKeyFor} (package khác, không gọi thẳng được). */
    private static String finalKeyOf(String stagingKey) {
        int slash = stagingKey.lastIndexOf('/');
        return stagingKey.substring(0, slash + 1) + "final/" + stagingKey.substring(slash + 1);
    }

    private JsonNode initiateMultipart(User editor, Workspace workspace) throws Exception {
        JsonNode data = initiate(editor, initiateBody(workspace, "retry.mp4", "video/mp4", MULTIPART_SIZE),
                UUID.randomUUID().toString());
        assertEquals(2, data.path("partsTotal").asInt());
        return data;
    }

    private void completeTwoParts(User editor, JsonNode data, org.springframework.test.web.servlet.ResultMatcher expected)
            throws Exception {
        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[{\"partNumber\":1,\"etag\":\"e1\"},{\"partNumber\":2,\"etag\":\"e2\"}]}"))
                .andExpect(expected);
    }

    @Test
    void aMultipartAssembledByAnEarlierAttemptCanStillBeCompleted() throws Exception {
        // N50: lượt trước ghép xong (uploadId đóng ở R2) rồi một bước sau lỗi ⇒ rollback về UPLOADING. Trước C2 lượt thử lại
        // nổ NoSuchUpload ⇒ 502 vĩnh viễn, version kẹt tới khi janitor đánh FAILED.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("n50a");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        JsonNode data = initiateMultipart(editor, workspace);
        String versionId = data.path("versionId").asString();
        var session = uploadSessionRepository.findByVersionId(versionId).orElseThrow();
        fakeR2Storage.putForTest(session.getR2Key(), assembledMp4(), "video/mp4");
        fakeR2Storage.completeMultipartUpload(session.getR2Key(), session.getR2UploadId(), List.of());

        completeTwoParts(editor, data, status().isOk());

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertNotEquals(ReviewPipelineStatus.UPLOADING, version.getPipelineStatus());
        assertEquals(finalKeyOf(session.getR2Key()), version.getR2Key());
        assertTrue(fakeR2Storage.exists(version.getR2Key()));
        assertFalse(fakeR2Storage.exists(session.getR2Key()));
    }

    @Test
    void aMultipartAlreadyPromotedByAnEarlierAttemptCanStillBeCompleted() throws Exception {
        // Biến thể muộn hơn: lượt trước ghép + copy sang key cuối + xoá staging rồi mới lỗi ⇒ staging không còn, key cuối có.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("n50b");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        JsonNode data = initiateMultipart(editor, workspace);
        String versionId = data.path("versionId").asString();
        var session = uploadSessionRepository.findByVersionId(versionId).orElseThrow();
        String finalKey = finalKeyOf(session.getR2Key());
        fakeR2Storage.putForTest(session.getR2Key(), assembledMp4(), "video/mp4");
        fakeR2Storage.completeMultipartUpload(session.getR2Key(), session.getR2UploadId(), List.of());
        fakeR2Storage.copyObject(session.getR2Key(), finalKey);
        fakeR2Storage.deleteObject(session.getR2Key());

        completeTwoParts(editor, data, status().isOk());

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertNotEquals(ReviewPipelineStatus.UPLOADING, version.getPipelineStatus());
        assertEquals(finalKey, version.getR2Key());
        assertTrue(fakeR2Storage.exists(finalKey));
    }

    @Test
    void anAssembledMultipartWithTheWrongSizeIsStillRejectedOnRetry() throws Exception {
        // Đường thử lại không được là cửa lách AF A1.1: object đã ghép vẫn phải đúng số byte khai.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("n50c");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        JsonNode data = initiateMultipart(editor, workspace);
        String versionId = data.path("versionId").asString();
        var session = uploadSessionRepository.findByVersionId(versionId).orElseThrow();
        fakeR2Storage.putForTest(session.getR2Key(), mp4Bytes(), "video/mp4");
        fakeR2Storage.completeMultipartUpload(session.getR2Key(), session.getR2UploadId(), List.of());

        completeTwoParts(editor, data, jsonPath("$.code").value(1339));

        assertEquals(ReviewPipelineStatus.FAILED, versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
    }

    @Test
    void abortingLeavesTheVersionFailedAndRemovesTheObject() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("abort");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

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

    // ---- OC C5 (N40(6) · Q-OC-10 = (b)): initiate nói rõ header phải gửi khi PUT ----------------------------------

    @Test
    void aSinglePartUploadTellsTheBrowserTheExactContentTypeItWasSignedWith() throws Exception {
        // Link 1 part ký content-type = mime ĐÃ CHUẨN HOÁ (AF C1). Trình duyệt gửi file.type thô ("Image/PNG") ⇒ R2 403
        // SignatureDoesNotMatch không kèm CORS ⇒ lỗi CORS giả. requiredHeaders là nguồn duy nhất đúng của header đó.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("c5single");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(initiateBody(workspace, "shot.png", "Image/PNG", 32L))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.partsTotal").value(1))
                .andExpect(jsonPath("$.data.requiredHeaders['Content-Type']").value("image/png"));
    }

    @Test
    void aMultipartUploadRequiresNoSignedHeaders() throws Exception {
        // Part multipart chỉ ký host ⇒ không header nào bắt buộc; map rỗng chứ không vắng mặt, để FE đọc một kiểu duy nhất.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("c5multi");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                initiateBody(workspace, "long.mp4", "video/mp4", 40L * 1024 * 1024))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.partsTotal").value(2))
                .andExpect(jsonPath("$.data.requiredHeaders").isMap())
                .andExpect(jsonPath("$.data.requiredHeaders").isEmpty());
    }

    @Test
    void anInvalidPartInCompleteIsRejectedBeforeAnythingIsClaimed() throws Exception {
        // OC C6 (N39(5)): @Valid chuyển từ List sang phần tử (HV000271) — ràng buộc của từng Part vẫn phải chạy.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("c6valid");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        JsonNode data = initiate(editor, initiateBody(workspace, "bad.mp4", "video/mp4", 40L * 1024 * 1024),
                UUID.randomUUID().toString());

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[{\"partNumber\":0,\"etag\":\"e1\"}]}"))
                .andExpect(status().isBadRequest());

        assertEquals(ReviewPipelineStatus.UPLOADING,
                versionRepository.findById(data.path("versionId").asString()).orElseThrow().getPipelineStatus());
    }

    // ---- OC C3 (N34(1) + N40(7)): abort trả counter thư mục, không để lại asset rỗng -------------------------------

    private void abort(User editor, JsonNode data) throws Exception {
        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/abort")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("FAILED"));
    }

    private ReviewFolder folderOfAsset(String assetId) {
        return folderRepository.findById(assetRepository.findById(assetId).orElseThrow().getFolderId()).orElseThrow();
    }

    @Test
    void abortingTheFirstUploadOfAFileGivesBackTheFolderCountersAndLeavesNoEmptyAsset() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("c3new");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        JsonNode data = initiate(editor, initiateBody(workspace, "gone.mp4", "video/mp4", 4096L),
                UUID.randomUUID().toString());
        String assetId = data.path("assetId").asString();
        String versionId = data.path("versionId").asString();
        assertEquals(1, folderOfAsset(assetId).getItemCount());
        assertEquals(4096L, folderOfAsset(assetId).getTotalSizeBytes());

        abort(editor, data);

        ReviewFolder folder = folderOfAsset(assetId);
        assertEquals(0, folder.getItemCount());
        assertEquals(0L, folder.getTotalSizeBytes());
        assertNotNull(assetRepository.findById(assetId).orElseThrow().getDeletedAt());
        assertNotNull(versionRepository.findById(versionId).orElseThrow().getDeletedAt());
    }

    @Test
    void abortingANewVersionOfAnExistingFileKeepsTheFileAndOnlyGivesBackItsBytes() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("c3ver");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        JsonNode first = initiate(editor, initiateBody(workspace, "keep.mp4", "video/mp4", 1000L),
                UUID.randomUUID().toString());
        String assetId = first.path("assetId").asString();
        String v1 = first.path("versionId").asString();
        Map<String, Object> body = new HashMap<>(initiateBody(workspace, "keep.mp4", "video/mp4", 3000L));
        body.put("assetId", assetId);
        JsonNode second = initiate(editor, body, UUID.randomUUID().toString());
        assertEquals(4000L, folderOfAsset(assetId).getTotalSizeBytes());

        abort(editor, second);

        assertNull(assetRepository.findById(assetId).orElseThrow().getDeletedAt());
        assertNull(versionRepository.findById(v1).orElseThrow().getDeletedAt());
        ReviewFolder folder = folderOfAsset(assetId);
        assertEquals(1, folder.getItemCount());
        assertEquals(1000L, folder.getTotalSizeBytes());
    }

    @Test
    void abortingAnUploadWhoseFileWasAlreadyTrashedDoesNotGiveTheBytesBackTwice() throws Exception {
        // Bỏ cả asset vào thùng rác khi upload còn chạy (trash theo asset/thư mục không chặn bản đang bay) ⇒ thùng rác đã trừ
        // counter. Abort sau đó không được trừ lần hai — counter âm là số hiển thị sai vĩnh viễn.
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("c3twice");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        JsonNode data = initiate(editor, initiateBody(workspace, "twice.mp4", "video/mp4", 4096L),
                UUID.randomUUID().toString());
        String assetId = data.path("assetId").asString();
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspace.getId(),
                                "items", List.of(Map.of("type", "ASSET", "id", assetId))))))
                .andExpect(status().isOk());
        assertEquals(0, folderOfAsset(assetId).getItemCount());
        assertEquals(0L, folderOfAsset(assetId).getTotalSizeBytes());

        abort(editor, data);

        assertEquals(0, folderOfAsset(assetId).getItemCount());
        assertEquals(0L, folderOfAsset(assetId).getTotalSizeBytes());
    }

    // ---- AF A1 (OPEN_ITEMS N43 (1)): kích thước thật ở complete + key cuối bất biến -------------------

    /**
     * D-AF-1 — quota "đặt chỗ" theo {@code sizeBytes} client khai ở initiate, còn presigned PUT không ký
     * {@code Content-Length}. Trước bản vá, complete chỉ hỏi object CÓ TỒN TẠI: khai 1 byte, PUT 5 GB là qua
     * cổng trần. Giờ complete so kích thước thật với số đã khai; lệch ⇒ xoá object, version FAILED (ghi bền
     * dù request trả lỗi), phiên đóng, mã 1339.
     */
    @Test
    void completeRejectsAnObjectWhoseRealSizeDiffersFromTheDeclaredOne() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User cheater = newUser("size");
        addMember(workspace, cheater, WorkspaceRole.ADMIN);

        // Khai 1 byte (qua cổng quota), PUT 64 byte.
        JsonNode data = initiate(cheater, initiateBody(workspace, "cheat.png", "image/png", 1L),
                UUID.randomUUID().toString());
        String versionId = data.path("versionId").asString();
        browserUploads(versionId, pngBytes());
        String stagingKey = versionRepository.findById(versionId).orElseThrow().getR2Key();
        String completeUrl = "/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete";

        mockMvc.perform(post(completeUrl)
                        .with(csrf())
                        .header("Authorization", bearerFor(cheater))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1339));

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.FAILED, version.getPipelineStatus(),
                "FAILED phải được ghi bền — request trả lỗi không được rollback nó về UPLOADING");
        assertFalse(fakeR2Storage.exists(stagingKey), "object lệch kích thước không được ở lại R2 (tính tiền hằng tháng)");
        assertNotNull(uploadSessionRepository.findByVersionId(versionId).orElseThrow().getAbortedAt());

        // Không có "thử vận may" lần hai trên cùng phiên.
        browserUploads(versionId, pngBytes());
        mockMvc.perform(post(completeUrl)
                        .with(csrf())
                        .header("Authorization", bearerFor(cheater))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1146));
    }

    /** Biến thể multipart: kích thước so SAU khi R2 ghép part — object ghép ra 0 byte trong khi khai 40 MB. */
    @Test
    void multipartCompleteChecksTheAssembledSizeAgainstTheDeclarationToo() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("mpsize");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        JsonNode data = initiate(editor, initiateBody(workspace, "big.mp4", "video/mp4", 40L * 1024 * 1024),
                UUID.randomUUID().toString());
        assertEquals(2, data.path("partsTotal").asInt());
        String versionId = data.path("versionId").asString();
        // Không PUT gì cả: FakeR2Storage ghép ra một object rỗng, đúng hình dạng "part ngắn hơn khai".

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[{\"partNumber\":1,\"etag\":\"e1\"},{\"partNumber\":2,\"etag\":\"e2\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1339));

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.FAILED, version.getPipelineStatus());
        assertFalse(fakeR2Storage.exists(version.getR2Key()));
    }

    /**
     * D-AF-2 — link PUT sống 24 giờ, nên sau khi version READY kẻ giữ link vẫn PUT lại được lên cùng key và
     * TRÁO nội dung khách đang xem. Complete copy server-side sang key cuối (byte không đi qua VPS) rồi xoá key
     * staging; {@code ReviewVersion.r2Key} trỏ vào key cuối — Mux, link tải, link khách đều đọc từ đó.
     */
    @Test
    void afterCompleteTheServedObjectLivesOnAFinalKeyTheUploadUrlCannotReach() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("finalkey");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        JsonNode data = initiate(editor, initiateBody(workspace, "shot.png", "image/png", (long) pngBytes().length),
                UUID.randomUUID().toString());
        String versionId = data.path("versionId").asString();
        String stagingKey = versionRepository.findById(versionId).orElseThrow().getR2Key();
        browserUploads(versionId, pngBytes());

        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parts\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("READY"));

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertNotEquals(stagingKey, version.getR2Key(), "key phục vụ phải khác key mà link PUT trỏ vào");
        assertEquals(stagingKey, uploadSessionRepository.findByVersionId(versionId).orElseThrow().getR2Key(),
                "phiên upload vẫn nhớ key staging — janitor dọn theo nó");
        assertTrue(fakeR2Storage.exists(version.getR2Key()));
        assertFalse(fakeR2Storage.exists(stagingKey), "key staging phải bị xoá — không để lại bản thứ hai tính tiền");

        // Kẻ giữ link PUT còn hạn ghi lại lên key cũ: bản đang phục vụ không đổi một byte.
        fakeR2Storage.putForTest(stagingKey, new byte[4096], "image/png");
        assertEquals(pngBytes().length, fakeR2Storage.headObject(version.getR2Key()).orElseThrow().sizeBytes());
    }

    // ---- AF C1 (OPEN_ITEMS N45 (1)): ảnh phải là ảnh raster thật --------------------------------------

    private org.springframework.test.web.servlet.ResultActions initiateRaw(User user, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/review/uploads/initiate")
                .with(csrf())
                .header("Authorization", bearerFor(user))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private org.springframework.test.web.servlet.ResultActions complete(User user, String uploadSessionId) throws Exception {
        return mockMvc.perform(post("/api/v1/review/uploads/" + uploadSessionId + "/complete")
                .with(csrf())
                .header("Authorization", bearerFor(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"parts\":[]}"));
    }

    /**
     * D-AF-11 — trước bản vá {@code resolveMediaKind} nhận mọi tiền tố {@code image/}: {@code image/svg+xml} (tài liệu mang được
     * {@code <script>}) vào như ảnh. Allowlist = đúng tập {@code MagicByteSniffer} nhận ra; bí danh Windows {@code image/jpg} được
     * nhận nhưng lưu dạng chuẩn; HEIC (Java đang nhận) vẫn qua.
     */
    @Test
    void initiateAcceptsOnlyRasterImageTypesTheSnifferKnows() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("allow");
        addMember(workspace, editor, WorkspaceRole.ADMIN);

        for (String mime : List.of("image/svg+xml", "image/x-icon", "image/vnd.adobe.photoshop")) {
            initiateRaw(editor, initiateBody(workspace, "x-" + UUID.randomUUID() + ".img", mime, 64L))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(jsonPath("$.code").value(1149));
        }

        JsonNode jpg = initiate(editor, initiateBody(workspace, "win.jpg", "image/jpg", 64L), UUID.randomUUID().toString());
        assertEquals("image/jpeg", versionRepository.findById(jpg.path("versionId").asString()).orElseThrow().getMimeType(),
                "bí danh được nhận nhưng mime lưu (và phục vụ lại) phải là dạng chuẩn");
        initiate(editor, initiateBody(workspace, "iphone.heic", "image/heic", 64L), UUID.randomUUID().toString());
    }

    /**
     * N45 (1) — khai {@code image/png} rồi PUT một SVG có script: trước bản vá ảnh vào READY không qua sniff nào (video thì có).
     * Sniff chạy trên KEY CUỐI (sau copy) — sniff key staging thì PUT lại lọt giữa sniff và copy. Sai ⇒ 1149, version FAILED ghi
     * bền, không object nào ở lại R2, phiên đóng.
     */
    @Test
    void completeRejectsAnImageWhoseBytesAreNotARasterImage() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("sniff");
        addMember(workspace, editor, WorkspaceRole.ADMIN);
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(document.domain)</script></svg>"
                .getBytes(StandardCharsets.UTF_8);

        JsonNode data = initiate(editor, initiateBody(workspace, "innocent.png", "image/png", (long) svg.length),
                UUID.randomUUID().toString());
        String versionId = data.path("versionId").asString();
        String stagingKey = versionRepository.findById(versionId).orElseThrow().getR2Key();
        browserUploads(versionId, svg);

        complete(editor, data.path("uploadSessionId").asString())
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(1149));

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.FAILED, version.getPipelineStatus(), "FAILED phải được ghi bền dù request trả lỗi");
        assertFalse(fakeR2Storage.exists(stagingKey));
        assertFalse(fakeR2Storage.exists(version.getR2Key()), "bản đã copy sang key cuối cũng phải bị xoá");
        assertNotNull(uploadSessionRepository.findByVersionId(versionId).orElseThrow().getAbortedAt());
        assertNull(assetRepository.findById(data.path("assetId").asString()).orElseThrow().getCurrentVersionId(),
                "version bị loại không được thành head");
    }

    // ---- AF C5 (OPEN_ITEMS N45 (3)): phiên upload thuộc về người up ----------------------------------

    /**
     * N45 (3) — trước bản vá mọi MEMBER cùng workspace complete/abort được upload của đồng nghiệp; abort xoá object R2 ⇒ phá lượt
     * upload đang chạy. Luồng hệ cũ ({@code upload-service.ts:405/548/677/728}): chỉ người up hoặc workspace ADMIN, cả resume,
     * complete, abort, poll. Java trả đúng mã che của {@code loadForCaller} (1145) — không lộ "phiên này có thật".
     */
    @Test
    void aColleagueCannotCompleteAbortOrPollSomeoneElsesUpload() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User uploader = newUser("owner_up");
        User colleague = newUser("colleague");
        addMember(workspace, uploader, WorkspaceRole.MEMBER);
        addMember(workspace, colleague, WorkspaceRole.MEMBER);

        // Editor scope: an editor can't upload at the root — they hand over work through their task.
        JsonNode data = initiateHandoff(uploader, newTask(workspace, uploader),
                initiateBody(workspace, "mine.png", "image/png", (long) pngBytes().length));
        String sessionId = data.path("uploadSessionId").asString();
        String versionId = data.path("versionId").asString();
        browserUploads(versionId, pngBytes());
        String stagingKey = versionRepository.findById(versionId).orElseThrow().getR2Key();

        complete(colleague, sessionId).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1145));
        mockMvc.perform(post("/api/v1/review/uploads/" + sessionId + "/abort")
                        .with(csrf())
                        .header("Authorization", bearerFor(colleague)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1145));
        mockMvc.perform(get("/api/v1/review/uploads/" + sessionId)
                        .header("Authorization", bearerFor(colleague)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1145));

        assertEquals(ReviewPipelineStatus.UPLOADING, versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
        assertTrue(fakeR2Storage.exists(stagingKey), "byte đồng nghiệp đang up không được bị xoá");
        complete(uploader, sessionId).andExpect(status().isOk()).andExpect(jsonPath("$.data.pipelineStatus").value("READY"));
    }

    @Test
    void aWorkspaceAdminCanStillAbortAMembersUpload() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User uploader = newUser("member_up");
        User admin = newUser("ws_admin");
        addMember(workspace, uploader, WorkspaceRole.MEMBER);
        addMember(workspace, admin, WorkspaceRole.ADMIN);

        // Editor scope: the member can't upload at the root — their upload is their task handoff.
        JsonNode data = initiateHandoff(uploader, newTask(workspace, uploader),
                initiateBody(workspace, "stuck.mp4", "video/mp4", 1024L));
        String sessionId = data.path("uploadSessionId").asString();

        mockMvc.perform(get("/api/v1/review/uploads/" + sessionId).header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/review/uploads/" + sessionId + "/abort")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineStatus").value("FAILED"));
    }

    /**
     * Editor scope: an editor (MEMBER) can't drop files at the workspace root (WORKSPACE_ACCESS_DENIED) nor into, or make a
     * folder inside, a folder that isn't theirs (REVIEW_FOLDER_NOT_FOUND, like a missing folder) — nothing is created —
     * but still hands over work for their own task.
     */
    @Test
    void anEditorCannotUploadAtTheRootOrIntoAFolderOutsideTheirScopeButStillHandsOverTheirTask() throws Exception {
        Workspace workspace = newWorkspace(WorkspaceStatus.ACTIVE);
        User editor = newUser("scope_editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        User admin = newUser("scope_admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        String library = createFolder(admin, workspace, "Library");
        Task own = newTask(workspace, editor);
        long versionsBefore = versionRepository.count();
        long foldersBefore = folderRepository.count();

        expectInitiateError("/api/v1/review/uploads/initiate", editor,
                initiateBody(workspace, "root.mp4", "video/mp4", 1024L), 403, 1103);
        expectInitiateError("/api/v1/review/uploads/initiate", editor,
                withField(initiateBody(workspace, "library.mp4", "video/mp4", 1024L), "folderId", library), 404, 1314);
        Map<String, Object> subfolder = new HashMap<>();
        subfolder.put("workspaceId", workspace.getId());
        subfolder.put("parentId", library);
        subfolder.put("name", "Mine");
        mockMvc.perform(post("/api/v1/review/folders")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(subfolder)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1314));
        // A folder at the root is not theirs to make either.
        mockMvc.perform(post("/api/v1/review/folders")
                        .with(csrf())
                        .header("Authorization", bearerFor(editor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspace.getId(), "name", "AtRoot"))))
                .andExpect(status().is4xxClientError());
        assertEquals(versionsBefore, versionRepository.count(), "nothing was created");
        assertEquals(foldersBefore, folderRepository.count(), "nothing was created");

        JsonNode handoff = initiateHandoff(editor, own, initiateBody(workspace, "deliverable.mp4", "video/mp4", 1024L));
        assertEquals(own.getId(), assetRepository.findById(handoff.path("assetId").asString()).orElseThrow().getTaskId());
    }

    // ---- IDOR ------------------------------------------------------------------------------------

    @Test
    void aForeignUploadSessionIsIndistinguishableFromOneThatNeverExisted() throws Exception {
        Workspace mine = newWorkspace(WorkspaceStatus.ACTIVE);
        Workspace theirs = newWorkspace(WorkspaceStatus.ACTIVE);
        User me = newUser("me");
        User them = newUser("them");
        addMember(mine, me, WorkspaceRole.ADMIN);
        addMember(theirs, them, WorkspaceRole.ADMIN);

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
        addMember(mine, me, WorkspaceRole.ADMIN);
        addMember(theirs, them, WorkspaceRole.ADMIN);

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
