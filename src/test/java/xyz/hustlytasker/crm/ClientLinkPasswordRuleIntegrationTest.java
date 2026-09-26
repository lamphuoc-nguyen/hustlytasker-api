package xyz.hustlytasker.crm;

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
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-R08 — a brand's "client links need a password" rule, on the review link it governs. The rule is request-time: a
 * link of that brand without a password stops opening, one with a password behaves normally, and the password can't be
 * taken off again while the rule is on.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClientLinkPasswordRuleIntegrationTest {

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
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;

    private static String guestIp() {
        return "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }

    private record Scene(Workspace workspace, User admin, Integer clientId, ShareLink share) {
    }

    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        String username = "u_" + UUID.randomUUID();
        User admin = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profile.getId());

        Task task = taskRepository.save(Task.builder().title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A5).workspaceId(ws.getId()).clientId(clientId)
                .value(BigDecimal.ZERO).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(ws.getId()).name("root").path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.getId()).taskId(task.getId())
                .name("cut_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.IMAGE).createdById(admin.getId()).build());
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(ws.getId())
                .fileName("v1.jpg").mediaKind(ReviewMediaKind.IMAGE).mimeType("image/jpeg").sizeBytes(5L)
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .r2Key("review/" + asset.getId() + "/v1").readyAt(LocalDateTime.now()).uploaderId(admin.getId()).build());
        asset.setCurrentVersionId(version.getId());
        assetRepository.save(asset);

        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(ws.getId()).taskId(task.getId())
                .name("CLIENT_BOARD").createdById(admin.getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), asset.getId());
        return new Scene(ws, admin, clientId, share);
    }

    private String auth(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    @Test
    void aBrandThatRequiresAPasswordKeepsPasswordLessLinksShut() throws Exception {
        Scene s = scene();
        String gate = "/api/v1/review/share/" + s.share().getSlug() + "/gate";
        String rule = "/api/v1/workspaces/" + s.workspace().getId() + "/crm/clients/" + s.clientId()
                + "/require-link-password";

        // Off: the link opens as any client link does.
        mockMvc.perform(get(gate).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OK"));

        mockMvc.perform(patch(rule).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"requireLinkPassword\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requireLinkPassword").value(true));

        // On, and this link has no password: it stops opening — the same answer as a link that never existed, since
        // asking for a password nobody set would leave the client nowhere.
        mockMvc.perform(get(gate).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNAVAILABLE"));

        // A password makes it a working link again — now behind the password screen.
        mockMvc.perform(patch("/api/v1/review/shares/" + s.share().getId())
                        .with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"password\":\"north-star-42\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasPassword").value(true));
        mockMvc.perform(get(gate).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PASSWORD_REQUIRED"));

        // And it can't be taken off again while the brand asks for it.
        mockMvc.perform(patch("/api/v1/review/shares/" + s.share().getId())
                        .with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1404));

        // Rule off again: removing the password is ordinary work.
        mockMvc.perform(patch(rule).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"requireLinkPassword\":false}"))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/v1/review/shares/" + s.share().getId())
                        .with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"password\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasPassword").value(false));
    }
}
