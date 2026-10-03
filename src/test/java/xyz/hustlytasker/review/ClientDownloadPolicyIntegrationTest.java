package xyz.hustlytasker.review;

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
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-R02 — the agency's download policy, on the client's own review link. One rule decides: ALWAYS hands over the
 * original, AFTER_APPROVAL (the default) waits for the client's approval of that exact version, MANUAL waits for the
 * team to open the task. A staff-made link (no task behind it) keeps its own flags, which is the only thing they still
 * decide.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClientDownloadPolicyIntegrationTest {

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

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;

    private static final String GUEST = "/api/v1/review/share/";

    private static String guestIp() {
        return "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }

    private record Scene(Workspace workspace, User admin, Task task, ReviewAsset asset, ReviewVersion version,
                         ShareLink share) {
    }

    /** A task with its client board link — the link "Approve & send" hands out. */
    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        String username = "u_" + UUID.randomUUID();
        User admin = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        Task task = taskRepository.save(Task.builder().title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A5).workspaceId(ws.getId()).value(BigDecimal.ZERO).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(ws.getId()).name("root").path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.getId()).taskId(task.getId())
                .name("cut_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.IMAGE).createdById(admin.getId()).build());
        String r2Key = "review/" + asset.getId() + "/v1";
        fakeR2Storage.putForTest(r2Key, "bytes".getBytes(), "image/jpeg");
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(ws.getId())
                .fileName("v1.jpg").mediaKind(ReviewMediaKind.IMAGE).mimeType("image/jpeg").sizeBytes(5L)
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .r2Key(r2Key).readyAt(LocalDateTime.now()).uploaderId(admin.getId()).build());
        asset.setCurrentVersionId(version.getId());
        assetRepository.save(asset);

        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(ws.getId()).taskId(task.getId())
                .name("CLIENT_BOARD").createdById(admin.getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), asset.getId());
        return new Scene(ws, admin, task, asset, version, share);
    }

    private String auth(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    private void setPolicy(Scene s, String policy) throws Exception {
        mockMvc.perform(patch("/api/v1/workspaces/" + s.workspace().getId() + "/settings")
                        .with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"clientDownloadPolicy\":\"" + policy + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clientDownloadPolicy").value(policy));
    }

    private org.springframework.test.web.servlet.ResultActions download(Scene s) throws Exception {
        return mockMvc.perform(get(GUEST + s.share().getSlug() + "/versions/" + s.version().getId() + "/download-url")
                .header("X-Forwarded-For", guestIp()));
    }

    @Test
    void theAgencyPolicyDecidesWhatTheClientCanTakeHome() throws Exception {
        Scene s = scene();

        // Default — "after approval": the board says so, and the original is refused until the client approves.
        mockMvc.perform(get(GUEST + s.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowDownload").value(true))
                .andExpect(jsonPath("$.data.downloadRule").value("AFTER_APPROVAL"));
        download(s).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1306));

        jdbc.update("UPDATE \"ReviewVersion\" SET \"reviewState\" = 'APPROVED' WHERE id = ?", s.version().getId());
        download(s).andExpect(status().isOk()).andExpect(jsonPath("$.data.url").isNotEmpty());

        // "Manual access": approval is no longer enough — the team opens this task, or nothing.
        setPolicy(s, "MANUAL");
        download(s).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1403));
        mockMvc.perform(get(GUEST + s.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(jsonPath("$.data.allowDownload").value(false))
                .andExpect(jsonPath("$.data.downloadRule").value("OFF"));

        Integer versionBefore = jdbc.queryForObject("SELECT version FROM \"Task\" WHERE id = ?", Integer.class, s.task().getId());
        String statusBefore = jdbc.queryForObject("SELECT status FROM \"Task\" WHERE id = ?", String.class, s.task().getId());
        mockMvc.perform(post("/api/v1/review/tasks/" + s.task().getId() + "/client-download")
                        .with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"granted\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.granted").value(true))
                .andExpect(jsonPath("$.data.policy").value("MANUAL"));
        // R7 (W1 fix): the grant is a targeted write that bumps the task's version — never a full-row entity save that
        // could write back a status read before a concurrent move.
        assertEquals(versionBefore + 1, jdbc.queryForObject("SELECT version FROM \"Task\" WHERE id = ?", Integer.class,
                s.task().getId()));
        assertEquals(statusBefore, jdbc.queryForObject("SELECT status FROM \"Task\" WHERE id = ?", String.class,
                s.task().getId()));
        download(s).andExpect(status().isOk());
        mockMvc.perform(get(GUEST + s.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(jsonPath("$.data.downloadRule").value("GRANTED"));

        // "Always allow": a version nobody approved, on a task nobody opened.
        setPolicy(s, "ALWAYS");
        jdbc.update("UPDATE \"ReviewVersion\" SET \"reviewState\" = 'AWAITING_REVIEW' WHERE id = ?", s.version().getId());
        jdbc.update("UPDATE \"Task\" SET \"clientDownloadGranted\" = false WHERE id = ?", s.task().getId());
        download(s).andExpect(status().isOk());
    }

    /** A link the team made by hand on the Files page has no task, so it keeps answering to its own flags. */
    @Test
    void aStaffMadeLinkStillFollowsItsOwnFlags() throws Exception {
        Scene s = scene();
        ShareLink staffLink = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(s.workspace().getId()).createdById(s.admin().getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), staffLink.getId(), s.asset().getId());
        setPolicy(s, "ALWAYS");

        mockMvc.perform(get(GUEST + staffLink.getSlug() + "/versions/" + s.version().getId() + "/download-url")
                        .header("X-Forwarded-For", guestIp()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1305));
    }
}
