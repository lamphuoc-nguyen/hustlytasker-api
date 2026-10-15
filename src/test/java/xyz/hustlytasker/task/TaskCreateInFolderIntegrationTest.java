package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Video review R1 (V08) against real Postgres: a task created inside a project subfolder is filed there by the create itself
 * ({@code projectFolderId} on {@code POST /workspaces/{ws}/tasks} and on every batch row) — there is no follow-up "move to
 * folder" call that could fail and leave it at the project's top level. A folder of another project is 1366, a folder of
 * another workspace (or a made-up id) is 1363, and in both cases nothing is created: a batch stays all-or-nothing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskCreateInFolderIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired ProjectFolderRepository projectFolderRepository;

    @Test
    void aSingleTaskIsFiledInItsSubfolderByTheCreateItself() throws Exception {
        Ws ws = newWorkspace("cf_single");
        Client project = newClient(ws, "DentalSale", null);
        ProjectFolder october = newFolder(ws, project, "October videos");

        String res = create(ws, Map.of("title", "Intro cut", "clientId", project.getId(),
                "projectFolderId", october.getId(), "kind", "MEDIA"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(res, "$.data.id");
        assertEquals(october.getId(), taskRepository.findById(id).orElseThrow().getProjectFolderId());

        // Blank = the project's top level, as before.
        String top = create(ws, Map.of("title", "Top level", "clientId", project.getId(), "projectFolderId", " "))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertNull(taskRepository.findById(JsonPath.<String>read(top, "$.data.id")).orElseThrow().getProjectFolderId());
    }

    @Test
    void aBatchFilesEveryRowInItsSubfolder() throws Exception {
        Ws ws = newWorkspace("cf_batch");
        Client project = newClient(ws, "Mayland", null);
        ProjectFolder folder = newFolder(ws, project, "Shorts");

        String res = batch(ws, List.of(
                row("Short 1", project, folder.getId()),
                row("Short 2", project, folder.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(2))
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(res, "$.data.taskIds");
        for (String id : ids) {
            assertEquals(folder.getId(), taskRepository.findById(id).orElseThrow().getProjectFolderId());
        }
    }

    @Test
    void aFolderOfAnotherProjectIsRefusedAndNothingIsCreated() throws Exception {
        Ws ws = newWorkspace("cf_mismatch");
        Client project = newClient(ws, "DentalSale", null);
        Client otherProject = newClient(ws, "Lumen", null);
        ProjectFolder othersFolder = newFolder(ws, otherProject, "Lumen October");

        create(ws, Map.of("title", "Wrong folder", "clientId", project.getId(), "projectFolderId", othersFolder.getId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1366));
        // A task without a project cannot be in a subfolder either.
        create(ws, Map.of("title", "No project", "projectFolderId", othersFolder.getId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1366));
        // Batch: the good first row is not written either.
        batch(ws, List.of(row("Good", otherProject, othersFolder.getId()), row("Bad", project, othersFolder.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1366));
        assertEquals(0, tasksIn(ws));
    }

    @Test
    void aFolderOfAnotherWorkspaceIsNotFoundLikeAMadeUpId() throws Exception {
        Ws ws = newWorkspace("cf_foreign");
        Ws other = newWorkspace("cf_foreign_other");
        Client project = newClient(ws, "DentalSale", null);
        // Same profile-level project id cannot be borrowed: the folder belongs to the other workspace.
        Client otherProject = newClient(other, "Other", null);
        ProjectFolder foreign = newFolder(other, otherProject, "Theirs");

        create(ws, Map.of("title", "Probe", "clientId", project.getId(), "projectFolderId", foreign.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1363));
        create(ws, Map.of("title", "Probe 2", "clientId", project.getId(), "projectFolderId", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1363));
        batch(ws, List.of(row("Probe 3", project, foreign.getId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1363));
        assertEquals(0, tasksIn(ws));
    }

    // ---------------------------------------------------------------------------------------------------------------

    record Ws(Profile profile, Workspace workspace, User admin) {
        String id() {
            return workspace.getId();
        }
    }

    private Ws newWorkspace(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        String name = tag + "_admin_" + UUID.randomUUID().toString().substring(0, 8);
        User admin = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        return new Ws(profile, workspace, admin);
    }

    private Client newClient(Ws ws, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID().toString().substring(0, 6))
                .profileId(ws.profile().getId()).parentId(parentId).status("ACTIVE").tier(ClientTier.standard)
                .inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private ProjectFolder newFolder(Ws ws, Client client, String name) {
        return projectFolderRepository.save(ProjectFolder.builder()
                .workspaceId(ws.id()).clientId(client.getId()).name(name).build());
    }

    private static Map<String, Object> row(String title, Client client, String folderId) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("title", title);
        row.put("clientId", client.getId());
        row.put("projectFolderId", folderId);
        return row;
    }

    private long tasksIn(Ws ws) {
        return taskRepository.findAll().stream().filter(t -> ws.id().equals(t.getWorkspaceId())).count();
    }

    private ResultActions create(Ws ws, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.id() + "/tasks").with(csrf())
                .header("Authorization", bearer(ws.admin())).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions batch(Ws ws, List<Map<String, Object>> rows) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rows", rows);
        body.put("skipInvalid", false);
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.id() + "/tasks/batch").with(csrf())
                .header("Authorization", bearer(ws.admin())).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
