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
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-E10 against real Postgres: a project's progress follows its stated formula (each task once; a parent counts the
 * share of its outputs the client approved; cancelled tasks and other projects don't count), and every output reports
 * its own saved decisions and frame size — what the page shows after a reload.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ProjectProgressIntegrationTest {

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
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;

    private Client client(Profile profile, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name).profileId(profile.getId()).parentId(parentId).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO)
                .updatedAt(LocalDateTime.now()).build());
    }

    private Task task(Workspace ws, Client client, User user, String status, TaskKind kind) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).status(status).kind(kind)
                .workspaceId(ws.getId()).clientId(client.getId()).assigneeId(user.getId()).value(BigDecimal.ZERO).build());
    }

    private void output(Workspace ws, ReviewFolder folder, Task task, User user, String name, ReviewState state,
                        Integer width, Integer height) {
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(folder.getId()).workspaceId(ws.getId())
                .taskId(task.getId()).name(name).mediaKind(ReviewMediaKind.VIDEO).createdById(user.getId()).build());
        ReviewVersion head = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(ws.getId()).fileName(name + ".mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY).reviewState(state).width(width).height(height)
                .uploaderId(user.getId()).build());
        asset.setCurrentVersionId(head.getId());
        assetRepository.save(asset);
    }

    @Test
    void progressFollowsItsFormulaAndOutputsCarryTheirOwnDecisions() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("PP_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PP_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        String username = "pp_" + UUID.randomUUID();
        User member = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(ws.getId())
                .role(WorkspaceRole.MEMBER).build());
        String auth = "Bearer " + jwtUtil.generateAccessToken(member.getId(), member.getRole().name(), member.getSessionVersion());

        Client brand = client(profile, "Northstar", null);
        Client campaign = client(profile, "September campaign", brand.getId());
        Client elsewhere = client(profile, "Lumen", null);

        task(ws, campaign, member, TaskStatusCatalog.COMPLETED, TaskKind.MEDIA);
        Task parent = task(ws, campaign, member, TaskStatusCatalog.REVIEW_A5, TaskKind.PARENT);
        task(ws, campaign, member, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA);
        task(ws, campaign, member, TaskStatusCatalog.CANCELLED, TaskKind.MEDIA);
        task(ws, elsewhere, member, TaskStatusCatalog.COMPLETED, TaskKind.MEDIA);

        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/")
                .depth(0).systemKey("root:" + UUID.randomUUID()).taskId(parent.getId()).build());
        output(ws, folder, parent, member, "Main video", ReviewState.APPROVED, 1920, 1080);
        output(ws, folder, parent, member, "Opening clip A", ReviewState.AWAITING_REVIEW, 1080, 1920);
        output(ws, folder, parent, member, "Opening clip B", ReviewState.AWAITING_REVIEW, 1080, 1920);

        // (1 completed + 1/3 of the parent) / 3 counted tasks = 44%. The brand page includes its campaign.
        for (Integer clientId : new Integer[]{campaign.getId(), brand.getId()}) {
            mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/projects/" + clientId + "/progress")
                            .header("Authorization", auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.taskCount").value(3))
                    .andExpect(jsonPath("$.data.completedTasks").value(1))
                    .andExpect(jsonPath("$.data.percent").value(44))
                    .andExpect(jsonPath("$.data.parents[0].taskId").value(parent.getId()))
                    .andExpect(jsonPath("$.data.parents[0].approvedOutputs").value(1))
                    .andExpect(jsonPath("$.data.parents[0].outputs").value(3));
        }
        // Another agency's (or an unknown) project answers the same as an empty one.
        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/projects/999999/progress").header("Authorization", auth))
                .andExpect(jsonPath("$.data.taskCount").value(0))
                .andExpect(jsonPath("$.data.percent").value(0));

        // Each output's saved state, straight from the server.
        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/tasks/media-summary").param("taskIds", parent.getId())
                        .header("Authorization", auth))
                .andExpect(jsonPath("$.data[0].outputCount").value(3))
                .andExpect(jsonPath("$.data[0].outputs[?(@.name == 'Main video')].reviewState").value("APPROVED"))
                .andExpect(jsonPath("$.data[0].outputs[?(@.name == 'Opening clip A')].reviewState").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.data[0].outputs[?(@.name == 'Opening clip A')].width").value(1080))
                .andExpect(jsonPath("$.data[0].outputs[?(@.name == 'Opening clip A')].height").value(1920));
    }
}
