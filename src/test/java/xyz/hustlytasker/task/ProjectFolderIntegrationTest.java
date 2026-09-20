package xyz.hustlytasker.task;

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
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Velox "Folders" view against real Postgres: the V32 {@code ProjectFolder} table (create/rename/delete, unique name per
 * project, cross-workspace probe), filing tasks through {@code bulk/folder} (same-project rule, per-row results), the
 * folder stats on the list, and deleting a folder un-filing its tasks instead of deleting them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ProjectFolderIntegrationTest {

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
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;

    private record Fixture(Workspace workspace, Profile profile, User admin) {
        String auth(JwtUtil jwt) {
            return "Bearer " + jwt.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        }
    }

    private Fixture newFixture(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name("Folders_" + tag + "_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Folders_" + tag + "_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder()
                .username("folders_" + tag + "_" + UUID.randomUUID())
                .email(tag + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        return new Fixture(ws, profile, admin);
    }

    private Client insertClient(String profileId, String name, Integer parentId) {
        return clientRepository.save(Client.builder()
                .name(name).profileId(profileId).parentId(parentId).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task insertTask(String workspaceId, String title, Integer clientId) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(workspaceId).clientId(clientId)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .isArchived(false).isPenalized(false).version(0).build());
    }

    private String createFolder(Fixture f, int clientId, String name) throws Exception {
        String res = mockMvc.perform(post("/api/v1/workspaces/" + f.workspace().getId() + "/project-folders").with(csrf())
                        .header("Authorization", f.auth(jwtUtil)).contentType("application/json")
                        .content("{\"clientId\":" + clientId + ",\"name\":\"" + name + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(res, "$.data.id");
    }

    @Test
    void folders_createRenameDelete_uniqueNamePerProject_andProbeSafe() throws Exception {
        Fixture f = newFixture("crud");
        Fixture other = newFixture("other");
        String auth = f.auth(jwtUtil);
        String base = "/api/v1/workspaces/" + f.workspace().getId() + "/project-folders";
        Client campaign = insertClient(f.profile().getId(), "September campaign", null);
        Client otherCampaign = insertClient(f.profile().getId(), "October launch", null);
        Client foreign = insertClient(other.profile().getId(), "Foreign", null);

        String production = createFolder(f, campaign.getId(), " Production ");
        // Same name, different case, same project => 1364; the same name in another project is fine.
        mockMvc.perform(post(base).with(csrf()).header("Authorization", auth).contentType("application/json")
                        .content("{\"clientId\":" + campaign.getId() + ",\"name\":\"production\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1364));
        createFolder(f, otherCampaign.getId(), "Production");
        // Another profile's client is not a project of this workspace.
        mockMvc.perform(post(base).with(csrf()).header("Authorization", auth).contentType("application/json")
                        .content("{\"clientId\":" + foreign.getId() + ",\"name\":\"X\"}"))
                .andExpect(status().is4xxClientError());

        mockMvc.perform(patch(base + "/" + production).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"Client revisions\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Client revisions"));

        mockMvc.perform(get(base + "?clientId=" + campaign.getId()).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("Client revisions"));
        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(jsonPath("$.data.length()").value(2));

        // Another workspace's admin can't touch it — same 404 as a made-up id.
        String otherBase = "/api/v1/workspaces/" + other.workspace().getId() + "/project-folders/" + production;
        mockMvc.perform(delete(otherBase).with(csrf()).header("Authorization", other.auth(jwtUtil)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1363));
    }

    @Test
    void bulkFolder_filesTasks_sameProjectOnly_statsCount_andDeleteUnfiles() throws Exception {
        Fixture f = newFixture("bulk");
        String auth = f.auth(jwtUtil);
        String ws = f.workspace().getId();
        Client campaign = insertClient(f.profile().getId(), "September campaign", null);
        Client elsewhere = insertClient(f.profile().getId(), "Lumen", null);
        String folder = createFolder(f, campaign.getId(), "Launch");

        Task a = insertTask(ws, "Main video", campaign.getId());
        Task b = insertTask(ws, "Opening clip", campaign.getId());
        Task cancelled = insertTask(ws, "Dropped", campaign.getId());
        Task wrongProject = insertTask(ws, "Other brand", elsewhere.getId());

        String body = "{\"projectFolderId\":\"" + folder + "\",\"items\":["
                + String.join(",", List.of(a, b, cancelled, wrongProject).stream()
                        .map(t -> "{\"taskId\":\"" + t.getId() + "\",\"version\":0}").toList()) + "]}";
        mockMvc.perform(post("/api/v1/workspaces/" + ws + "/tasks/bulk/folder").with(csrf())
                        .header("Authorization", auth).contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(3))
                .andExpect(jsonPath("$.data.failed").value(1))
                .andExpect(jsonPath("$.data.results[3].code").value(1366));
        assertEquals(folder, taskRepository.findById(a.getId()).orElseThrow().getProjectFolderId());
        assertEquals(1, taskRepository.findById(a.getId()).orElseThrow().getVersion());

        // A cancelled task stays filed but doesn't count as a deliverable.
        Task dropped = taskRepository.findById(cancelled.getId()).orElseThrow();
        dropped.setStatus(TaskStatusCatalog.CANCELLED);
        taskRepository.saveAndFlush(dropped);
        mockMvc.perform(get("/api/v1/workspaces/" + ws + "/project-folders?clientId=" + campaign.getId())
                        .header("Authorization", auth))
                .andExpect(jsonPath("$.data[0].taskCount").value(2))
                .andExpect(jsonPath("$.data[0].updatedAt").isNotEmpty());
        mockMvc.perform(get("/api/v1/workspaces/" + ws + "/tasks?clientId=" + campaign.getId()).header("Authorization", auth))
                .andExpect(jsonPath("$.data.content[?(@.id == '" + a.getId() + "')].projectFolderId").value(
                        org.hamcrest.Matchers.contains(folder)));

        mockMvc.perform(delete("/api/v1/workspaces/" + ws + "/project-folders/" + folder).with(csrf())
                        .header("Authorization", auth))
                .andExpect(status().isOk());
        Task after = taskRepository.findById(a.getId()).orElseThrow();
        assertTrue(after.getProjectFolderId() == null, "deleting a folder un-files its tasks");
        assertEquals("Main video", after.getTitle());
    }
}
