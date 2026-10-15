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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Video-review R6 (V14, spec §3.7 / §5.4) — upload intent is said, never guessed:
 * <ul>
 *   <li>{@code NEW_ASSET} never stacks onto a same-named file (the name gets " (n)");</li>
 *   <li>{@code NEW_VERSION} goes onto {@code assetId} whatever the file is called;</li>
 *   <li>the task's review page "New version" names the task's own asset on the task-upload route (C2);</li>
 *   <li>no intent = the name-match behaviour of before, for MCP and older clients;</li>
 *   <li>a replayed Idempotency-Key re-signs the same session — a retry never makes a second asset or version.</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewUploadIntentIntegrationTest {

    private static final String INITIATE = "/api/v1/review/uploads/initiate";
    private static final String TASK_INITIATE = "/api/v1/review/task-upload/initiate";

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

    // ================================================================================ NEW_ASSET

    @Test
    void newAssetIntoAFolderNeverStacksOntoASameNamedFile() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        String folderId = createFolder(admin, workspace, "Client A");

        JsonNode first = initiate(INITIATE, admin, with(body(workspace, "Logo.mp4", "video/mp4", 700L),
                "folderId", folderId, "intent", "NEW_ASSET"), key());
        JsonNode second = initiate(INITIATE, admin, with(body(workspace, "logo.MP4", "video/mp4", 300L),
                "folderId", folderId, "intent", "NEW_ASSET"), key());
        JsonNode third = initiate(INITIATE, admin, with(body(workspace, "Logo.mp4", "video/mp4", 100L),
                "folderId", folderId, "intent", "NEW_ASSET"), key());

        assertNotEquals(first.path("assetId").asString(), second.path("assetId").asString());
        assertEquals(1, second.path("versionNumber").asInt(), "a new file starts at v1");
        assertEquals("Logo.mp4", asset(first).getName());
        assertEquals("logo (2).MP4", asset(second).getName(), "the taken name gets ' (n)' before the extension");
        assertEquals("Logo (3).mp4", asset(third).getName());
        assertEquals(1, versionsOf(first).size(), "the first file never got a second version");
        ReviewFolder folder = folderRepository.findById(folderId).orElseThrow();
        assertEquals(3, folder.getItemCount());
        assertEquals(1100L, folder.getTotalSizeBytes());
    }

    @Test
    void newAssetWithNoTargetLandsAtTheRootAsItsOwnFile() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);

        JsonNode first = initiate(INITIATE, admin, body(workspace, "cut.mp4", "video/mp4", 10L), key());
        JsonNode second = initiate(INITIATE, admin, with(body(workspace, "cut.mp4", "video/mp4", 10L),
                "intent", "NEW_ASSET"), key());

        assertNotEquals(first.path("assetId").asString(), second.path("assetId").asString());
        ReviewFolder root = folderRepository
                .findBySystemKey(ReviewFolderPathResolver.rootSystemKey(workspace.getId())).orElseThrow();
        assertEquals(root.getId(), asset(second).getFolderId());
        assertEquals("cut (2).mp4", asset(second).getName());
    }

    @Test
    void withoutAnIntentASameNamedFileStillBecomesTheNextVersion() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        String folderId = createFolder(admin, workspace, "Legacy");

        JsonNode first = initiate(INITIATE, admin, with(body(workspace, "Logo.png", "image/png", 7L),
                "folderId", folderId), key());
        JsonNode second = initiate(INITIATE, admin, with(body(workspace, "logo.PNG", "image/png", 3L),
                "folderId", folderId), key());

        assertEquals(first.path("assetId").asString(), second.path("assetId").asString(), "F06 name match, unchanged");
        assertEquals(2, second.path("versionNumber").asInt());
    }

    // ================================================================================ NEW_VERSION

    @Test
    void newVersionGoesOntoTheNamedAssetWhateverTheFileIsCalled() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        String folderId = createFolder(admin, workspace, "Drops");
        JsonNode first = initiate(INITIATE, admin, with(body(workspace, "interview.mp4", "video/mp4", 10L),
                "folderId", folderId, "intent", "NEW_ASSET"), key());
        String assetId = first.path("assetId").asString();

        JsonNode second = initiate(INITIATE, admin, with(body(workspace, "interview FINAL v2.mov", "video/quicktime", 20L),
                "assetId", assetId, "intent", "NEW_VERSION"), key());

        assertEquals(assetId, second.path("assetId").asString());
        assertEquals(2, second.path("versionNumber").asInt());
        assertEquals("interview.mp4", assetRepository.findById(assetId).orElseThrow().getName(), "the file keeps its name");
        assertEquals(List.of("interview FINAL v2.mov", "interview.mp4"),
                versionsOf(first).stream().map(v -> v.getFileName()).toList(),
                "each version keeps its own original file name, newest first");
        assertEquals(1, folderRepository.findById(folderId).orElseThrow().getItemCount(), "a version is not a new item");
    }

    @Test
    void anIntentThatDoesNotMatchItsTargetIsRefused() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        String folderId = createFolder(admin, workspace, "F");
        String assetId = initiate(INITIATE, admin, body(workspace, "a.mp4", "video/mp4", 10L), key())
                .path("assetId").asString();

        expectError(INITIATE, admin, with(body(workspace, "b.mp4", "video/mp4", 10L),
                "folderId", folderId, "intent", "NEW_VERSION"), 400, 1327);
        expectError(INITIATE, admin, with(body(workspace, "b.mp4", "video/mp4", 10L),
                "intent", "NEW_VERSION"), 400, 1327);
        expectError(INITIATE, admin, with(body(workspace, "b.mp4", "video/mp4", 10L),
                "assetId", assetId, "intent", "NEW_ASSET"), 400, 1327);
        expectError(INITIATE, admin, with(body(workspace, "still.png", "image/png", 10L),
                "assetId", assetId, "intent", "NEW_VERSION"), 409, 1328);
        assertEquals(1, versionRepository
                .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(workspace.getId(), assetId).size());
    }

    // ================================================================================ C2 — the task's own "New version"

    @Test
    void theTaskPageNewVersionNamesTheTasksOwnAssetSoADifferentFileNameIsStillAVersion() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor);

        JsonNode first = initiate(TASK_INITIATE, editor, with(body(workspace, "cut v1.mp4", "video/mp4", 10L),
                "taskId", task.getId()), key());
        String assetId = first.path("assetId").asString();

        // Before R6 a different name on C2 made a second output; with the asset named it is v2 of the same one.
        JsonNode second = initiate(TASK_INITIATE, editor, with(body(workspace, "totally different.mp4", "video/mp4", 10L),
                "taskId", task.getId(), "assetId", assetId), key());

        assertEquals(assetId, second.path("assetId").asString());
        assertEquals(2, second.path("versionNumber").asInt());
        assertEquals(task.getId(), assetRepository.findById(assetId).orElseThrow().getTaskId());
        assertEquals(1, assetRepository.findAll().stream().filter(a -> task.getId().equals(a.getTaskId())).count());
    }

    @Test
    void theTaskRouteRefusesAnyOtherTargetWithTheSameCode() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task mine = newTask(workspace, editor);
        Task other = newTask(workspace, editor);
        String otherTasksAsset = initiate(TASK_INITIATE, editor, with(body(workspace, "o.mp4", "video/mp4", 10L),
                "taskId", other.getId()), key()).path("assetId").asString();
        String libraryAsset = initiate(INITIATE, admin, body(workspace, "lib.mp4", "video/mp4", 10L), key())
                .path("assetId").asString();
        String folderId = createFolder(admin, workspace, "Somewhere");
        Map<String, Object> base = with(body(workspace, "x.mp4", "video/mp4", 10L), "taskId", mine.getId());

        String anotherTask = expectError(TASK_INITIATE, editor, with(base, "assetId", otherTasksAsset), 400, 1327);
        String notATaskAsset = expectError(TASK_INITIATE, editor, with(base, "assetId", libraryAsset), 400, 1327);
        String fiction = expectError(TASK_INITIATE, editor, with(base, "assetId", UUID.randomUUID().toString()), 400, 1327);
        expectError(TASK_INITIATE, editor, with(base, "folderId", folderId), 400, 1327);
        assertEquals(anotherTask, notATaskAsset);
        assertEquals(anotherTask, fiction, "no probing of asset ids through the handoff");
        assertEquals(1, versionRepository.findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(
                workspace.getId(), otherTasksAsset).size(), "another task's output never receives a version");
    }

    @Test
    void anImageCannotBecomeTheNextVersionOfTheTasksVideo() throws Exception {
        Workspace workspace = newWorkspace();
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = newTask(workspace, editor);
        String assetId = initiate(TASK_INITIATE, editor, with(body(workspace, "cut.mp4", "video/mp4", 10L),
                "taskId", task.getId()), key()).path("assetId").asString();

        expectError(TASK_INITIATE, editor, with(body(workspace, "still.png", "image/png", 10L),
                "taskId", task.getId(), "assetId", assetId), 409, 1328);
    }

    // ================================================================================ idempotent retry

    @Test
    void aRetryWithTheSameKeyResignsTheSameSessionAndCreatesNothingNew() throws Exception {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        String folderId = createFolder(admin, workspace, "Retry");
        Map<String, Object> request = with(body(workspace, "clip.mp4", "video/mp4", 10L),
                "folderId", folderId, "intent", "NEW_ASSET");
        String stableKey = key();

        JsonNode first = initiate(INITIATE, admin, request, stableKey);
        // The response was lost: the browser retries with the key it kept for this file.
        JsonNode retry = initiate(INITIATE, admin, request, stableKey);

        assertEquals(first.path("uploadSessionId").asString(), retry.path("uploadSessionId").asString());
        assertEquals(first.path("assetId").asString(), retry.path("assetId").asString());
        assertTrue(retry.path("reused").asBoolean());
        assertEquals(1, assetRepository.findAll().stream().filter(a -> folderId.equals(a.getFolderId())).count(),
                "no 'clip (2).mp4' from a retry");
        assertEquals(1, folderRepository.findById(folderId).orElseThrow().getItemCount());
        assertEquals(1, uploadSessionRepository.findAll().stream()
                .filter(u -> u.getIdempotencyKey().endsWith(":" + stableKey)).count());
    }

    // ================================================================================ fixtures

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private ReviewAsset asset(JsonNode initiated) {
        return assetRepository.findById(initiated.path("assetId").asString()).orElseThrow();
    }

    private List<xyz.hustlytasker.review.entity.ReviewVersion> versionsOf(JsonNode initiated) {
        ReviewAsset asset = asset(initiated);
        return versionRepository.findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(
                asset.getWorkspaceId(), asset.getId());
    }

    private Map<String, Object> body(Workspace workspace, String fileName, String mimeType, long sizeBytes) {
        return Map.of("workspaceId", workspace.getId(), "fileName", fileName, "mimeType", mimeType, "sizeBytes", sizeBytes);
    }

    private static Map<String, Object> with(Map<String, Object> body, Object... pairs) {
        Map<String, Object> copy = new HashMap<>(body);
        for (int i = 0; i < pairs.length; i += 2) {
            copy.put((String) pairs[i], pairs[i + 1]);
        }
        return copy;
    }

    private JsonNode initiate(String url, User user, Map<String, Object> body, String idempotencyKey) throws Exception {
        MvcResult result = mockMvc.perform(post(url)
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private String expectError(String url, User user, Map<String, Object> body, int httpStatus, int code) throws Exception {
        return mockMvc.perform(post(url)
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .header("Idempotency-Key", key())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(code))
                .andReturn().getResponse().getContentAsString();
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
                .status(TaskStatusCatalog.IN_PROGRESS).assigneeId(assignee.getId())
                .isArchived(false).version(0).build());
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

    private void addMember(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }
}
