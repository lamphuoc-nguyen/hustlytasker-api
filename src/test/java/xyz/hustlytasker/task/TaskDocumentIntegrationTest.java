package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-D26 "New task" type picker against real Postgres: the kind is stored at creation (single and batch), and a
 * Document task's text autosaves with its own compare-and-set counter — independent of the task's version.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskDocumentIntegrationTest {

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

    private User member(Workspace ws, WorkspaceRole role) {
        User user = userRepository.save(User.builder().username("td_" + UUID.randomUUID()).displayName("Td " + role)
                .email("td" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private static String doc(String html, int baseVersion) {
        return "{\"html\":\"" + html + "\",\"baseVersion\":" + baseVersion + "}";
    }

    // OC D7 (OPEN_ITEMS N30 (b)): `skipInvalid` từng là `boolean` — Jackson bind qua constructor all-args, trường vắng thành
    // null, null vào boolean ⇒ HttpMessageNotReadable ⇒ 400 lỗi chung. Trường là tuỳ chọn (mặc định false) nên bỏ nó phải 200.
    @Test
    void batchWithoutSkipInvalid_isAcceptedWithTheDefaultFalse() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("D7_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("D7_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks/batch")
                        .with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rows\":[{\"title\":\"No skipInvalid field\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskIds.length()").value(1));
    }

    @Test
    void documentTaskSavesItsTextWithItsOwnCounter() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("TD_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("TD_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN);
        User writer = member(ws, WorkspaceRole.MEMBER);
        User other = member(ws, WorkspaceRole.MEMBER);

        // Created as a document, assigned to the writer.
        String created = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks")
                        .with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"September campaign brief\",\"type\":\"Brief\",\"kind\":\"DOCUMENT\","
                                + "\"assigneeId\":\"" + writer.getId() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("DOCUMENT"))
                .andReturn().getResponse().getContentAsString();
        String taskId = JsonPath.read(created, "$.data.id");
        String url = "/api/v1/tasks/" + taskId + "/document";

        // Editor scope: another editor (MEMBER) doesn't see a task assigned to someone else — same 404 as a missing one.
        mockMvc.perform(get(url).header("Authorization", auth(other)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
        mockMvc.perform(get(url).header("Authorization", auth(writer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.documentVersion").value(0))
                .andExpect(jsonPath("$.data.canEdit").value(true));

        // The assignee writes; a stale base version is refused, never merged.
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(writer)).contentType(MediaType.APPLICATION_JSON)
                        .content(doc("<p>Hook: three seconds</p>", 0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.documentVersion").value(1))
                .andExpect(jsonPath("$.data.documentUpdatedBy.userId").value(writer.getId()));
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content(doc("<p>Mine</p>", 0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1384));
        // ...nor can they write it: still the generic not-found, never a hint that it exists.
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(other)).contentType(MediaType.APPLICATION_JSON)
                        .content(doc("<p>Nope</p>", 1)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
        // A member who can see a document but doesn't hold it — one still in the marketplace pool — reads but can't write.
        String pooled = JsonPath.read(mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks")
                        .with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Unclaimed brief\",\"type\":\"Brief\",\"kind\":\"DOCUMENT\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.id");
        mockMvc.perform(get("/api/v1/tasks/" + pooled + "/document").header("Authorization", auth(other)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canEdit").value(false));
        mockMvc.perform(put("/api/v1/tasks/" + pooled + "/document").with(csrf()).header("Authorization", auth(other))
                        .contentType(MediaType.APPLICATION_JSON).content(doc("<p>Nope</p>", 0)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1386));

        // A status change doesn't bump the document counter nor write older text back — and vice versa.
        Task before = taskRepository.findById(taskId).orElseThrow();
        mockMvc.perform(patch("/api/v1/tasks/" + taskId + "/status").with(csrf()).header("Authorization", auth(writer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"" + TaskStatusCatalog.IN_PROGRESS + "\",\"version\":" + before.getVersion() + "}"))
                .andExpect(status().isOk());
        mockMvc.perform(get(url).header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.html").value("<p>Hook: three seconds</p>"))
                .andExpect(jsonPath("$.data.documentVersion").value(1))
                .andExpect(jsonPath("$.data.canEdit").value(true));
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content(doc("<p>Hook: two seconds</p>", 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.documentVersion").value(2));
        assertThat(taskRepository.findById(taskId).orElseThrow().getVersion()).isEqualTo(before.getVersion() + 1);

        // Media tasks (the default) have no document; the batch path stores the kind too.
        String batch = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks/batch")
                        .with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rows\":[{\"title\":\"Launch clip\"},{\"title\":\"Launch pack\",\"kind\":\"PARENT\"}],"
                                + "\"skipInvalid\":false}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(batch, "$.data.taskIds");
        assertThat(taskRepository.findById(ids.get(0)).orElseThrow().getKind()).isEqualTo(TaskKind.MEDIA);
        assertThat(taskRepository.findById(ids.get(1)).orElseThrow().getKind()).isEqualTo(TaskKind.PARENT);
        mockMvc.perform(get("/api/v1/tasks/" + ids.get(0) + "/document").header("Authorization", auth(admin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1385));
        String list = mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/tasks").header("Authorization", auth(admin)))
                .andReturn().getResponse().getContentAsString();
        List<String> parentKinds = JsonPath.read(list, "$.data.content[?(@.id == '" + ids.get(1) + "')].kind");
        assertThat(parentKinds).containsExactly("PARENT");
    }

    /** VX-D27: several assignees plus "nobody", and task kinds, filtered in the database. */
    @Test
    void listFiltersByAssigneesNobodyAndKind() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("TF_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("TF_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN);
        User an = member(ws, WorkspaceRole.MEMBER);
        User minh = member(ws, WorkspaceRole.MEMBER);
        java.util.function.BiFunction<User, TaskKind, Task> task = (who, kind) -> taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID()).workspaceId(ws.getId()).kind(kind)
                .status(TaskStatusCatalog.statusForAssignee(who == null ? null : who.getId()))
                .assigneeId(who == null ? null : who.getId()).isArchived(false).isPenalized(false).version(0).build());
        task.apply(an, TaskKind.MEDIA);
        task.apply(an, TaskKind.DOCUMENT);
        task.apply(minh, TaskKind.PARENT);
        task.apply(null, TaskKind.MEDIA);
        task.apply(null, TaskKind.DOCUMENT);

        String base = "/api/v1/workspaces/" + ws.getId() + "/tasks";
        mockMvc.perform(get(base).header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.totalElements").value(5));
        mockMvc.perform(get(base).param("assigneeIds", "UNASSIGNED").header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mockMvc.perform(get(base).param("assigneeIds", an.getId(), "UNASSIGNED").header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.totalElements").value(4));
        mockMvc.perform(get(base).param("kinds", "DOCUMENT").header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mockMvc.perform(get(base).param("kinds", "MEDIA", "PARENT").param("assigneeIds", an.getId(), minh.getId())
                        .header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.totalElements").value(2));
    }
}
