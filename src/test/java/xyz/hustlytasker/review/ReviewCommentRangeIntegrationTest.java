package xyz.hustlytasker.review;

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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Video-review R6 (V12, spec §3.7 / §5.1) — a timeline range must stay inside the video: {@code timecodeMs + durationMs}
 * never beyond the version's length (existing 1295), for staff and for guests on a review link. The comment model is
 * unchanged; the drawing format (v1 freehand or v2 shapes) is opaque JSON to the server. The versions list carries the
 * frame rate the review page uses to nudge a range by one frame.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewCommentRangeIntegrationTest {

    private static final int VIDEO_DURATION_MS = 20_000;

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
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;

    @Test
    void aRangeEndingExactlyAtTheEndIsAcceptedAndOneMsBeyondIsRefused() throws Exception {
        Scene s = scene(VIDEO_DURATION_MS);

        postComment(s.version(), s.editor(), ranged(6_100, VIDEO_DURATION_MS - 6_100))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.timecodeMs").value(6_100))
                .andExpect(jsonPath("$.data.durationMs").value(VIDEO_DURATION_MS - 6_100));

        postComment(s.version(), s.editor(), ranged(6_100, VIDEO_DURATION_MS - 6_100 + 1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1295));
        assertEquals(1, reload(s.version()).getCommentCount(), "the refused range wrote nothing");
    }

    @Test
    void theFrameIoExampleRangeAndAPointCommentStillWork() throws Exception {
        Scene s = scene(VIDEO_DURATION_MS);

        // 0:06.1 – 0:11.5 (5.4 s), the master plan's example.
        postComment(s.version(), s.editor(), ranged(6_100, 5_400)).andExpect(status().isCreated());
        // A point (equal handles on the page): no durationMs at all.
        postComment(s.version(), s.editor(), Map.of("body", "point", "timecodeMs", 6_100)).andExpect(status().isCreated());
        assertEquals(2, reload(s.version()).getCommentCount());
    }

    @Test
    void aHugeLengthCannotWrapAroundIntoAValidRange() throws Exception {
        Scene s = scene(VIDEO_DURATION_MS);

        postComment(s.version(), s.editor(), ranged(1_000, Integer.MAX_VALUE))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1295));
        assertEquals(0, reload(s.version()).getCommentCount());
    }

    @Test
    void withoutAKnownLengthTheRangeIsNotChecked() throws Exception {
        Scene s = scene(null);

        postComment(s.version(), s.editor(), ranged(1_000, 999_000)).andExpect(status().isCreated());
    }

    @Test
    void aGuestRangeFollowsTheSameRule() throws Exception {
        Scene s = scene(VIDEO_DURATION_MS);
        ShareLink share = shareLinkFor(s);

        postGuestComment(share, s.version(), ranged(15_000, 6_000))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1295));
        postGuestComment(share, s.version(), ranged(15_000, 5_000))
                .andExpect(status().isCreated());
    }

    @Test
    void aRangeWithAShapesDrawingIsStoredAsGiven() throws Exception {
        Scene s = scene(VIDEO_DURATION_MS);
        // Drawing format v2 (lib/review-drawing.ts): line / arrow / rect / pen in 0..1 of the video picture.
        Map<String, Object> drawing = Map.of("kind", "shapes", "v", 2, "items", List.of(
                Map.of("tool", "rect", "color", "#ef4444", "width", 0.006, "x", 0.1, "y", 0.2, "w", 0.3, "h", 0.25),
                Map.of("tool", "arrow", "color", "#facc15", "width", 0.006, "from", List.of(0.5, 0.5), "to", List.of(0.8, 0.2)),
                Map.of("tool", "pen", "color", "#ffffff", "width", 0.006, "points", List.of(List.of(0.1, 0.1), List.of(0.2, 0.3)))));
        Map<String, Object> body = new HashMap<>(ranged(6_100, 5_400));
        body.put("annotation", drawing);

        postComment(s.version(), s.editor(), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.annotation.kind").value("shapes"))
                .andExpect(jsonPath("$.data.annotation.items[0].tool").value("rect"))
                .andExpect(jsonPath("$.data.annotation.items[1].to[0]").value(0.8))
                .andExpect(jsonPath("$.data.durationMs").value(5_400));
    }

    @Test
    void theVersionsListCarriesTheFrameRate() throws Exception {
        Scene s = scene(VIDEO_DURATION_MS);
        ReviewVersion version = reload(s.version());
        version.setFpsNumerator(30000);
        version.setFpsDenominator(1001);
        versionRepository.save(version);

        mockMvc.perform(get("/api/v1/review/assets/" + s.asset().getId() + "/versions")
                        .header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versions[0].fpsNumerator").value(30000))
                .andExpect(jsonPath("$.data.versions[0].fpsDenominator").value(1001))
                .andExpect(jsonPath("$.data.versions[0].width").value(1080))
                .andExpect(jsonPath("$.data.versions[0].height").value(1920));
    }

    // ================================================================================ fixtures

    private record Scene(Workspace workspace, User admin, User editor, Task task, ReviewAsset asset, ReviewVersion version) {
    }

    private Scene scene(Integer durationMs) {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A2)
                .workspaceId(workspace.getId())
                .assigneeId(editor.getId())
                .value(BigDecimal.ZERO)
                .build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(workspace.getId())
                .name("root")
                .path("/")
                .depth(0)
                .systemKey("root:" + UUID.randomUUID())
                .taskId(task.getId())
                .build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId())
                .workspaceId(workspace.getId())
                .taskId(task.getId())
                .name("asset_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO)
                .createdById(editor.getId())
                .build());
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(1)
                .workspaceId(workspace.getId())
                .fileName("portrait.mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes(1024L)
                .durationMs(durationMs)
                .width(1080)
                .height(1920)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(editor.getId())
                .build());
        ReviewAsset fresh = assetRepository.findById(asset.getId()).orElseThrow();
        fresh.setCurrentVersionId(version.getId());
        assetRepository.save(fresh);
        return new Scene(workspace, admin, editor, task, fresh, version);
    }

    private static Map<String, Object> ranged(int timecodeMs, int durationMs) {
        return Map.of("body", "Tighten this part", "timecodeMs", timecodeMs, "durationMs", durationMs);
    }

    private ShareLink shareLinkFor(Scene s) {
        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(s.workspace().getId()).createdById(s.admin().getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false)
                .build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), s.asset().getId());
        return share;
    }

    private ResultActions postComment(ReviewVersion version, User caller, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/review/versions/" + version.getId() + "/comments")
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions postGuestComment(ShareLink share, ReviewVersion version, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("versionId", version.getId());
        body.put("guestName", "Guest Test");
        body.put("guestEmail", "guest-" + UUID.randomUUID() + "@example.com");
        return mockMvc.perform(post("/api/v1/review/share/" + share.getSlug() + "/comments")
                .with(csrf())
                .header("X-Forwarded-For", "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ReviewVersion reload(ReviewVersion version) {
        return versionRepository.findById(version.getId()).orElseThrow();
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
