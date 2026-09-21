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
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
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

import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Velox Storage page (VX-D24) against real Postgres: the agency-wide breakdown (deliverables / raw sources / old
 * versions / trash, across every workspace of the agency, nothing of another agency) and the finder's filters.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class StorageOverviewIntegrationTest {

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
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewFolderPathResolver folderPathResolver;

    private Workspace newWorkspace(Profile profile) {
        return workspaceRepository.save(Workspace.builder().name("Storage_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private User member(Workspace ws, WorkspaceRole role) {
        User user = userRepository.save(User.builder().username("storage_" + UUID.randomUUID())
                .email("s" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** Who uploads the fixtures (asset/version rows need an uploader). */
    private User uploader;

    /** A live asset with versions of the given sizes; the last is current. */
    private ReviewAsset newAsset(Workspace ws, String name, String taskId, String clientId, ReviewMediaKind kind, long... sizes) {
        ReviewFolder root = folderPathResolver.ensureRootFolder(ws.getId(), null);
        ReviewAsset asset = assetRepository.saveAndFlush(ReviewAsset.builder().folderId(root.getId())
                .workspaceId(ws.getId()).taskId(taskId).clientId(clientId).name(name).mediaKind(kind)
                .createdById(uploader.getId()).build());
        ReviewVersion last = null;
        for (int i = 0; i < sizes.length; i++) {
            last = versionRepository.saveAndFlush(ReviewVersion.builder().assetId(asset.getId())
                    .versionNumber(i + 1).workspaceId(ws.getId()).fileName(name).mediaKind(kind)
                    .mimeType(kind == ReviewMediaKind.VIDEO ? "video/mp4" : "image/png").sizeBytes(sizes[i])
                    .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                    .uploaderId(uploader.getId()).build());
        }
        assetRepository.setCurrentVersion(asset.getId(), last.getId());
        return asset;
    }

    @Test
    void theBreakdownSplitsTheAgencysBytesByWhatTheyAreAndTheFinderFilters() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("Storage_" + UUID.randomUUID()).build());
        Workspace september = newWorkspace(agency);
        Workspace october = newWorkspace(agency);
        User admin = member(september, WorkspaceRole.ADMIN);
        User plainMember = member(september, WorkspaceRole.MEMBER);
        uploader = admin;
        Workspace foreign = newWorkspace(profileRepository.save(Profile.builder().name("Other_" + UUID.randomUUID()).build()));

        Task task = taskRepository.save(Task.builder().title("Main video").workspaceId(september.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).isPenalized(false).version(0).build());
        // Deliverable: V1 100 (old) + V2 300 (current). Raw: 1000 in September, 50 in October (same agency).
        newAsset(september, "Main video.mp4", task.getId(), "7", ReviewMediaKind.VIDEO, 100, 300);
        ReviewAsset raw = newAsset(september, "Campaign raw.mp4", null, "7", ReviewMediaKind.VIDEO, 1000);
        newAsset(october, "Thumbnail.png", null, null, ReviewMediaKind.IMAGE, 50);
        // Another agency's bytes never show up.
        newAsset(foreign, "Not ours.mp4", null, null, ReviewMediaKind.VIDEO, 9999);
        // In the trash: a deleted version of the raw file's asset.
        ReviewVersion trashed = versionRepository.saveAndFlush(ReviewVersion.builder().assetId(raw.getId())
                .versionNumber(9).workspaceId(september.getId()).fileName("old.mp4").mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4").sizeBytes(700L).pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(admin.getId()).build());
        trashed.setDeletedAt(LocalDateTime.now());
        versionRepository.saveAndFlush(trashed);

        mockMvc.perform(get("/api/v1/review/storage").param("workspaceId", september.getId()).header("Authorization", auth(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliverablesBytes").value(300))
                .andExpect(jsonPath("$.data.rawSourcesBytes").value(1050))
                .andExpect(jsonPath("$.data.oldVersionsBytes").value(100))
                .andExpect(jsonPath("$.data.otherBytes").value(0))
                .andExpect(jsonPath("$.data.trashBytes").value(700))
                .andExpect(jsonPath("$.data.countedBytes").value(1450))
                .andExpect(jsonPath("$.data.trashRetentionDays").value(30));
        // Same gate as the Files page: workspace managers only.
        mockMvc.perform(get("/api/v1/review/storage").param("workspaceId", september.getId()).header("Authorization", auth(plainMember)))
                .andExpect(status().is4xxClientError());

        // Finder: biggest first by default; filters narrow it.
        mockMvc.perform(get("/api/v1/review/storage/files").param("workspaceId", september.getId()).header("Authorization", auth(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.files.length()").value(2))
                .andExpect(jsonPath("$.data.files[0].name").value("Campaign raw.mp4"))
                .andExpect(jsonPath("$.data.files[0].category").value("RAW_SOURCE"))
                .andExpect(jsonPath("$.data.files[1].versionCount").value(2))
                .andExpect(jsonPath("$.data.files[1].totalBytes").value(400))
                .andExpect(jsonPath("$.data.files[1].taskTitle").value("Main video"));
        mockMvc.perform(get("/api/v1/review/storage/files").param("workspaceId", september.getId())
                        .param("category", "DELIVERABLE").header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.files.length()").value(1))
                .andExpect(jsonPath("$.data.files[0].name").value("Main video.mp4"));
        mockMvc.perform(get("/api/v1/review/storage/files").param("workspaceId", september.getId())
                        .param("minBytes", "500").param("q", "raw").header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.files.length()").value(1));
        // A LIKE wildcard in the search box is text, not a pattern.
        mockMvc.perform(get("/api/v1/review/storage/files").param("workspaceId", september.getId())
                        .param("q", "%").header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.files.length()").value(0));
        mockMvc.perform(get("/api/v1/review/storage/files").param("workspaceId", september.getId())
                        .param("category", "NONSENSE").header("Authorization", auth(admin)))
                .andExpect(status().isBadRequest());
    }
}
