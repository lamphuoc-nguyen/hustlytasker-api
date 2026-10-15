package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Velox Phase 4 against real Postgres: the task-row media summary (output count, latest version, poster only for a READY
 * video, workspace-scoped), the project folder (idempotent by clientId, survives a rename, "/" in the name), and
 * {@code rawFootageUrl} read from canonical resource items on the task list (legacy import is covered by V97).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class VeloxTaskMediaIntegrationTest {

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
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ReviewFolderPathResolver folderPathResolver;
    @Autowired private ClientRepository clientRepository;

    private record Tenant(String ws, User member) {}

    private Tenant newTenant(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name("Velox_" + tag + "_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Velox_" + tag + "_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User member = userRepository.save(User.builder().username("velox_" + tag + "_" + UUID.randomUUID())
                .email(tag + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(member.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        return new Tenant(ws.getId(), member);
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Task newTask(String ws, String resources) {
        return taskRepository.save(Task.builder().title("T").workspaceId(ws).resources(resources)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0).build());
    }

    /** Editor scope: the tenant's member is an editor (MEMBER), so the tasks they read have to be assigned to them. */
    private Task newTask(String ws, String resources, User assignee) {
        Task task = newTask(ws, resources);
        task.setAssigneeId(assignee.getId());
        task.setStatus(TaskStatusCatalog.IN_PROGRESS);
        return taskRepository.save(task);
    }

    private User newMember(String ws) {
        User user = userRepository.save(User.builder().username("velox_m_" + UUID.randomUUID())
                .email("m" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws).role(WorkspaceRole.MEMBER).build());
        return user;
    }

    private Client newClient(String ws, String name) {
        String profileId = workspaceRepository.findById(ws).orElseThrow().getProfileId();
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID()).profileId(profileId)
                .status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    /** An output of {@code task} whose current version is {@code versionNumber}, READY video with a playback id or not. */
    private ReviewVersion newOutput(Tenant t, ReviewFolder folder, String taskId, int versionNumber, boolean playable) {
        ReviewAsset asset = assetRepository.saveAndFlush(ReviewAsset.builder().folderId(folder.getId()).workspaceId(t.ws())
                .taskId(taskId).name("a_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(t.member().getId()).build());
        ReviewVersion version = versionRepository.saveAndFlush(ReviewVersion.builder().assetId(asset.getId())
                .versionNumber(versionNumber).workspaceId(t.ws()).fileName("v.mp4").mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4").sizeBytes(1L)
                .pipelineStatus(playable ? ReviewPipelineStatus.READY : ReviewPipelineStatus.PROCESSING)
                .muxPlaybackId(playable ? "pb-" + UUID.randomUUID() : null).durationMs(playable ? 42_000 : null)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(t.member().getId()).build());
        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        return version;
    }

    private ReviewComment newComment(ReviewVersion version, String parentId, boolean resolved) {
        return commentRepository.saveAndFlush(ReviewComment.builder().versionId(version.getId()).parentId(parentId)
                .body("fix").internal(true).authorId(version.getUploaderId())
                .resolvedAt(resolved ? java.time.LocalDateTime.now() : null).build());
    }

    @Test
    void mediaSummary_countsOutputs_latestVersion_posterOnlyWhenPlayable_andIsWorkspaceScoped() throws Exception {
        Tenant t = newTenant("media");
        Tenant other = newTenant("other");
        ReviewFolder root = folderPathResolver.ensureRootFolder(t.ws(), t.member().getId());
        ReviewFolder otherRoot = folderPathResolver.ensureRootFolder(other.ws(), other.member().getId());

        Task twoOutputs = newTask(t.ws(), null, t.member());
        ReviewVersion first = newOutput(t, root, twoOutputs.getId(), 1, false);
        ReviewVersion second = newOutput(t, root, twoOutputs.getId(), 3, true);
        // Open feedback: 2 unresolved threads across the outputs; a reply and a resolved thread don't count.
        ReviewComment open = newComment(first, null, false);
        newComment(first, open.getId(), false);
        newComment(second, null, false);
        newComment(second, null, true);
        Task stillProcessing = newTask(t.ws(), null, t.member());
        newOutput(t, root, stillProcessing.getId(), 2, false);
        Task noOutputs = newTask(t.ws(), null, t.member());
        Task foreign = newTask(other.ws(), null);
        newOutput(other, otherRoot, foreign.getId(), 1, true);
        // Editor scope: a colleague's task in the same workspace is dropped like a foreign id, outputs or not.
        Task colleagues = newTask(t.ws(), null, newMember(t.ws()));
        newOutput(t, root, colleagues.getId(), 1, true);

        String url = "/api/v1/workspaces/" + t.ws() + "/tasks/media-summary?taskIds="
                + String.join(",", twoOutputs.getId(), stillProcessing.getId(), noOutputs.getId(), foreign.getId(),
                colleagues.getId());
        mockMvc.perform(get(url).header("Authorization", auth(t.member())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].outputCount").value(2))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].latestVersion").value(3))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].thumbnailToken").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].durationMs").value(42_000))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].openFeedbackCount").value(2))
                // Expand variants: both outputs, oldest first, each with its own version and open feedback.
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].outputs[*].versionNumber")
                        .value(org.hamcrest.Matchers.contains(1, 3)))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].outputs[*].openFeedbackCount")
                        .value(org.hamcrest.Matchers.contains(1, 1)))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + twoOutputs.getId() + "')].outputs[0].thumbnailToken")
                        .value(org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + stillProcessing.getId() + "')].openFeedbackCount").value(0))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + stillProcessing.getId() + "')].latestVersion").value(2))
                .andExpect(jsonPath("$.data[?(@.taskId == '" + stillProcessing.getId() + "')].playbackId").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())));

        // Not a member of the other workspace — refused outright, not an empty list.
        mockMvc.perform(get("/api/v1/workspaces/" + other.ws() + "/tasks/media-summary?taskIds=" + foreign.getId())
                        .header("Authorization", auth(t.member())))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void projectFolder_isCreatedOnce_foundAfterRename_andSanitizesSlash() throws Exception {
        Tenant t = newTenant("folder");
        // Editor scope: an editor opens a project's folder only for a project they have a task in.
        Client project = newClient(t.ws(), "Northstar");
        Task theirs = newTask(t.ws(), null, t.member());
        theirs.setClientId(project.getId());
        taskRepository.save(theirs);
        Client notTheirs = newClient(t.ws(), "Elsewhere");
        mockMvc.perform(post("/api/v1/review/project-folders").with(csrf())
                        .header("Authorization", auth(t.member())).contentType("application/json")
                        .content("{\"workspaceId\":\"" + t.ws() + "\",\"clientId\":" + notTheirs.getId()
                                + ",\"name\":\"Elsewhere\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1314));

        String body = "{\"workspaceId\":\"" + t.ws() + "\",\"clientId\":" + project.getId()
                + ",\"name\":\"Northstar / September\"}";

        String first = mockMvc.perform(post("/api/v1/review/project-folders").with(csrf())
                        .header("Authorization", auth(t.member())).contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Northstar - September"))
                .andReturn().getResponse().getContentAsString();
        String folderId = com.jayway.jsonpath.JsonPath.read(first, "$.data.id");

        // Renamed by someone in Files — still the same folder, found by clientId.
        ReviewFolder folder = folderRepository.findById(folderId).orElseThrow();
        folder.setName("Renamed by hand");
        folderRepository.saveAndFlush(folder);

        mockMvc.perform(post("/api/v1/review/project-folders").with(csrf())
                        .header("Authorization", auth(t.member())).contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(folderId))
                .andExpect(jsonPath("$.data.name").value("Renamed by hand"));
        assertEquals(String.valueOf(project.getId()), folderRepository.findById(folderId).orElseThrow().getClientId());
    }

    @Test
    void taskList_rawFootageUrl_usesMigratedItems_andDoesNotResurrectDeletedLegacyValues() throws Exception {
        Tenant t = newTenant("raw");
        // Editor scope: the member's task list is their own tasks, so these are assigned to them.
        Task packed = newTask(t.ws(), "RAW: https://drive.example.com/raw | BROLL:  | SUBMISSION: ", t.member());
        Task legacy = newTask(t.ws(), "https://legacy.example.com/raw", t.member());
        Task none = newTask(t.ws(), null, t.member());
        // These rows are inserted after Flyway. Reproduce V97's imported items; retained legacy columns are
        // recovery evidence, never a read fallback after an item has been removed.
        jdbc.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url) VALUES (?,?,?,'RAW_FOOTAGE','URL',?)",
                UUID.randomUUID().toString(), packed.getId(), t.ws(), "https://drive.example.com/raw");
        jdbc.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url) VALUES (?,?,?,'RAW_FOOTAGE','URL',?)",
                UUID.randomUUID().toString(), legacy.getId(), t.ws(), "https://legacy.example.com/raw");

        String url = "/api/v1/workspaces/" + t.ws() + "/tasks";
        mockMvc.perform(get(url).header("Authorization", auth(t.member())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[?(@.id == '" + packed.getId() + "')].rawFootageUrl")
                        .value("https://drive.example.com/raw"))
                .andExpect(jsonPath("$.data.content[?(@.id == '" + legacy.getId() + "')].rawFootageUrl")
                        .value("https://legacy.example.com/raw"))
                .andExpect(jsonPath("$.data.content[?(@.id == '" + none.getId() + "')].rawFootageUrl").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())));
        jdbc.update("DELETE FROM \"TaskResourceItem\" WHERE \"taskId\"=?", packed.getId());
        mockMvc.perform(get(url).header("Authorization", auth(t.member())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[?(@.id == '" + packed.getId() + "')].rawFootageUrl").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())));
    }
}
