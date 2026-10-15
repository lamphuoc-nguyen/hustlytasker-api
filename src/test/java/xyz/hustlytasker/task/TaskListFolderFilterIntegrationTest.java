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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Video review R1 (V08) against real Postgres: {@code GET /workspaces/{ws}/tasks?projectFolderId=X} returns only the tasks
 * filed in subfolder X — in the database, together with the other filters (project, status, kinds) — so List and Kanban of a
 * subfolder show exactly what its Folders tile shows. The visibility rules are unchanged: an editor still sees only their own
 * tasks (the folder narrows them, never widens them), and another workspace's folder id is an empty page, not a probe.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskListFolderFilterIntegrationTest {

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
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired ProjectFolderRepository projectFolderRepository;

    @Test
    void aSubfolderListsOnlyItsOwnTasksWithEveryOtherFilter() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("lf_" + UUID.randomUUID()).build());
        Workspace ws = newWorkspace(profile, "lf");
        User admin = newMember(ws, "lf_admin", WorkspaceRole.ADMIN);
        Client project = newClient(profile, "DentalSale");
        ProjectFolder x = newFolder(ws, project, "X");
        ProjectFolder y = newFolder(ws, project, "Y");

        Task x1 = newTask(ws, project, x, "x1", null, TaskKind.MEDIA);
        Task x2 = newTask(ws, project, x, "x2", null, TaskKind.DOCUMENT);
        Task y1 = newTask(ws, project, y, "y1", null, TaskKind.MEDIA);
        Task top = newTask(ws, project, null, "top", null, TaskKind.MEDIA);

        String base = "/api/v1/workspaces/" + ws.getId() + "/tasks?size=100&clientId=" + project.getId();
        assertEquals(Set.of(x1.getId(), x2.getId()), ids(admin, base + "&projectFolderId=" + x.getId()));
        assertEquals(Set.of(y1.getId()), ids(admin, base + "&projectFolderId=" + y.getId()));
        // Without a folder: the whole project, as before.
        assertEquals(Set.of(x1.getId(), x2.getId(), y1.getId(), top.getId()), ids(admin, base));
        // The folder alone (no clientId) and combined with another filter.
        assertEquals(Set.of(x1.getId(), x2.getId()),
                ids(admin, "/api/v1/workspaces/" + ws.getId() + "/tasks?size=100&projectFolderId=" + x.getId()));
        assertEquals(Set.of(x2.getId()), ids(admin, base + "&projectFolderId=" + x.getId() + "&kinds=DOCUMENT"));
        // Blank = any folder.
        assertEquals(4, ids(admin, base + "&projectFolderId=").size());
    }

    @Test
    void anEditorStillSeesOnlyTheirOwnTasksInsideTheFolder() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("lfe_" + UUID.randomUUID()).build());
        Workspace ws = newWorkspace(profile, "lfe");
        User editor = newMember(ws, "lfe_editor", WorkspaceRole.MEMBER);
        User otherEditor = newMember(ws, "lfe_other", WorkspaceRole.MEMBER);
        Client project = newClient(profile, "Mayland");
        ProjectFolder x = newFolder(ws, project, "X");

        Task mine = newTask(ws, project, x, "mine", editor.getId(), TaskKind.MEDIA);
        newTask(ws, project, x, "theirs", otherEditor.getId(), TaskKind.MEDIA);
        newTask(ws, project, null, "mine at top", editor.getId(), TaskKind.MEDIA);

        String url = "/api/v1/workspaces/" + ws.getId() + "/tasks?size=100&clientId=" + project.getId()
                + "&projectFolderId=" + x.getId();
        assertEquals(Set.of(mine.getId()), ids(editor, url));
        // An assignee filter naming someone else is still ignored for an editor.
        assertEquals(Set.of(mine.getId()), ids(editor, url + "&assigneeIds=" + otherEditor.getId()));
    }

    @Test
    void anotherWorkspacesFolderIsAnEmptyPage() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("lfo_" + UUID.randomUUID()).build());
        Workspace ws = newWorkspace(profile, "lfo");
        Workspace other = newWorkspace(profile, "lfo_other");
        User admin = newMember(ws, "lfo_admin", WorkspaceRole.ADMIN);
        Client project = newClient(profile, "Shared brand");
        ProjectFolder theirs = newFolder(other, project, "Theirs");
        newTask(other, project, theirs, "their task", null, TaskKind.MEDIA);
        newTask(ws, project, null, "our task", null, TaskKind.MEDIA);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/tasks?projectFolderId=" + theirs.getId())
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isOk());
        assertEquals(Set.of(), ids(admin, "/api/v1/workspaces/" + ws.getId() + "/tasks?projectFolderId=" + theirs.getId()));
        assertEquals(Set.of(), ids(admin, "/api/v1/workspaces/" + ws.getId() + "/tasks?projectFolderId="
                + UUID.randomUUID()));
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Set<String> ids(User caller, String url) throws Exception {
        String res = mockMvc.perform(get(url).header("Authorization", bearer(caller)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(res, "$.data.content[*].id");
        return Set.copyOf(ids);
    }

    private Workspace newWorkspace(Profile profile, String tag) {
        return workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private User newMember(Workspace ws, String tag, WorkspaceRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private Client newClient(Profile profile, String name) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID().toString().substring(0, 6))
                .profileId(profile.getId()).status("ACTIVE").tier(ClientTier.standard)
                .inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private ProjectFolder newFolder(Workspace ws, Client client, String name) {
        return projectFolderRepository.save(ProjectFolder.builder()
                .workspaceId(ws.getId()).clientId(client.getId()).name(name).build());
    }

    private Task newTask(Workspace ws, Client client, ProjectFolder folder, String title, String assigneeId, TaskKind kind) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(ws.getId()).profileId(ws.getProfileId()).clientId(client.getId())
                .projectFolderId(folder == null ? null : folder.getId())
                .assigneeId(assigneeId).kind(kind)
                .status(assigneeId == null ? TaskStatusCatalog.WAITING_FOR_ASSIGN : TaskStatusCatalog.statusForAssignee(assigneeId))
                .isArchived(false).version(0).build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
