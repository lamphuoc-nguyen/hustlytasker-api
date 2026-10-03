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

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-E04 against real Postgres: a document is frozen into numbered versions; notes quote the text they are about and
 * the version on screen; commenting is for every member, deciding a suggestion only for those who may edit the text.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskDocumentReviewIntegrationTest {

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
    @Autowired private TaskRepository taskRepository;

    private User member(Workspace ws, WorkspaceRole role) {
        User user = userRepository.save(User.builder().username("dr_" + UUID.randomUUID()).displayName("Dr " + role)
                .email("dr" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /**
     * Editor scope: a MEMBER only sees a task they hold or one still in the marketplace pool. So the "member who reads
     * but doesn't hold it" is played while the document waits in the pool (an admin drafts it); once it is assigned,
     * every other editor loses it entirely (TASK_NOT_FOUND) and only its holder (and admins) decide.
     */
    @Test
    void aDocumentIsReviewedAgainstItsWords() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("DR_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("DR_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN);
        User writer = member(ws, WorkspaceRole.MEMBER);
        User reviewer = member(ws, WorkspaceRole.MEMBER);

        // Unassigned: the document sits in the marketplace pool, so every member sees it.
        String created = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks")
                        .with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Launch video script\",\"kind\":\"DOCUMENT\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String taskId = JsonPath.read(created, "$.data.id");
        String base = "/api/v1/tasks/" + taskId + "/document";

        // Nothing to freeze yet.
        mockMvc.perform(post(base + "/versions").with(csrf()).header("Authorization", auth(admin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1397));

        mockMvc.perform(put(base).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"html\":\"<p>Make your next launch impossible to miss.</p>\",\"baseVersion\":0}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(base + "/versions").with(csrf()).header("Authorization", auth(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.number").value(1));
        // Unchanged text: the same version, not a copy. A reviewer who doesn't hold the task can't freeze one.
        mockMvc.perform(post(base + "/versions").with(csrf()).header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.number").value(1));
        mockMvc.perform(post(base + "/versions").with(csrf()).header("Authorization", auth(reviewer)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(base + "/versions").header("Authorization", auth(reviewer)))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].html").doesNotExist());
        mockMvc.perform(get(base + "/versions/1").header("Authorization", auth(reviewer)))
                .andExpect(jsonPath("$.data.html").value("<p>Make your next launch impossible to miss.</p>"));

        // A comment quotes what it's about, on version 1.
        String comment = mockMvc.perform(post(base + "/comments").with(csrf()).header("Authorization", auth(reviewer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"revision\":1,\"quote\":\"impossible to miss\",\"quotePrefix\":\"next launch \","
                                + "\"quoteSuffix\":\".\",\"quoteStart\":22,\"body\":\"Tighten the opening\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("COMMENT"))
                .andExpect(jsonPath("$.data.revision").value(1))
                .andExpect(jsonPath("$.data.quote").value("impossible to miss"))
                .andExpect(jsonPath("$.data.canResolve").value(true))
                .andReturn().getResponse().getContentAsString();
        String commentId = JsonPath.read(comment, "$.data.id");
        // A suggestion: a replacement for the quote. The reviewer may propose it but not decide it.
        String suggestion = mockMvc.perform(post(base + "/comments").with(csrf()).header("Authorization", auth(reviewer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"SUGGESTION\",\"revision\":1,\"quote\":\"next launch\",\"suggestion\":\"autumn launch\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canDecide").value(false))
                .andReturn().getResponse().getContentAsString();
        String suggestionId = JsonPath.read(suggestion, "$.data.id");
        mockMvc.perform(patch(base + "/comments/" + suggestionId + "/status").with(csrf()).header("Authorization", auth(reviewer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1400));

        // Malformed notes: a suggestion without a quote, a comment on a version that doesn't exist, a reply to a reply.
        mockMvc.perform(post(base + "/comments").with(csrf()).header("Authorization", auth(reviewer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"SUGGESTION\",\"suggestion\":\"x\"}"))
                .andExpect(jsonPath("$.code").value(1398));
        mockMvc.perform(post(base + "/comments").with(csrf()).header("Authorization", auth(reviewer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":9,\"body\":\"hm\"}"))
                .andExpect(jsonPath("$.code").value(1398));
        String reply = mockMvc.perform(post(base + "/comments").with(csrf()).header("Authorization", auth(writer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parentId\":\"" + commentId + "\",\"body\":\"Done\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentId").value(commentId))
                .andReturn().getResponse().getContentAsString();
        mockMvc.perform(post(base + "/comments").with(csrf()).header("Authorization", auth(writer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"" + JsonPath.read(reply, "$.data.id") + "\",\"body\":\"again\"}"))
                .andExpect(jsonPath("$.code").value(1398));

        // Resolved by someone who may edit the text; only the author deletes, and the replies go with it.
        mockMvc.perform(patch(base + "/comments/" + commentId + "/status").with(csrf()).header("Authorization", auth(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}"))
                .andExpect(jsonPath("$.data.status").value("RESOLVED"));
        mockMvc.perform(delete(base + "/comments/" + commentId).with(csrf()).header("Authorization", auth(writer)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1399));
        mockMvc.perform(delete(base + "/comments/" + commentId).with(csrf()).header("Authorization", auth(reviewer)))
                .andExpect(status().isOk());

        // The writer picks the task up: from now on it is theirs, and gone for every other editor.
        Task held = taskRepository.findById(taskId).orElseThrow();
        held.setAssigneeId(writer.getId());
        held.setStatus(TaskStatusCatalog.IN_PROGRESS);
        taskRepository.saveAndFlush(held);
        mockMvc.perform(get(base + "/comments").header("Authorization", auth(reviewer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
        mockMvc.perform(patch(base + "/comments/" + suggestionId + "/status").with(csrf()).header("Authorization", auth(reviewer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"REJECTED\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));

        // The holder decides the suggestion — once.
        mockMvc.perform(patch(base + "/comments/" + suggestionId + "/status").with(csrf()).header("Authorization", auth(writer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.resolvedBy.userId").value(writer.getId()));
        mockMvc.perform(patch(base + "/comments/" + suggestionId + "/status").with(csrf()).header("Authorization", auth(writer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"REJECTED\"}"))
                .andExpect(jsonPath("$.code").value(1398));

        mockMvc.perform(get(base + "/comments").header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(suggestionId));
    }
}
