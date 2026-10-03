package xyz.hustlytasker.task;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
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
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec v2 §14 end to end on Postgres: the V67 columns, a menu move and a bulk move each writing one row, the staff-only
 * read API with the editor scope, and readers of "entered status X" ignoring skipped rows.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskStatusHistoryIntegrationTest {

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
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private ObjectMapper objectMapper;

    private record Scene(Workspace workspace, User admin, User editor, User otherEditor, Task task) {
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private void member(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private Scene scene(String status) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser("admin");
        User editor = newUser("editor");
        User other = newUser("other");
        member(ws, admin, WorkspaceRole.ADMIN);
        member(ws, editor, WorkspaceRole.MEMBER);
        member(ws, other, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder().title("Cut").workspaceId(ws.getId()).profileId(profile.getId())
                .status(status).assigneeId(editor.getId()).assignedById(admin.getId()).value(BigDecimal.ZERO)
                .isArchived(false).isPenalized(false).version(0).build());
        return new Scene(ws, admin, editor, other, task);
    }

    private String history(Task task) {
        return "/api/v1/tasks/" + task.getId() + "/status-history";
    }

    @Test
    void aMenuMoveWritesOneManualRowThatStaffCanRead() throws Exception {
        Scene s = scene(TaskStatusCatalog.ASSIGNED);

        mockMvc.perform(patch("/api/v1/tasks/" + s.task().getId() + "/status").with(csrf())
                        .header("Authorization", bearer(s.editor())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", TaskStatusCatalog.IN_PROGRESS, "version", 0))))
                .andExpect(status().isOk());

        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId());
        assertEquals(1, rows.size());
        TaskStatusHistory row = rows.get(0);
        assertEquals(TaskStatusHistory.Outcome.CHANGED, row.getOutcome());
        assertEquals(TaskStatusHistory.Trigger.MANUAL, row.getTrigger());
        assertEquals(TaskStatusHistory.ActorType.USER, row.getActorType());
        assertEquals(TaskStatusHistory.Source.INTERNAL, row.getSource());
        assertEquals(s.editor().getId(), row.getChangedByUserId());

        // The manager reads it in the task detail.
        mockMvc.perform(get(history(s.task())).header("Authorization", bearer(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].fromStatus").value(TaskStatusCatalog.ASSIGNED))
                .andExpect(jsonPath("$.data[0].toStatus").value(TaskStatusCatalog.IN_PROGRESS))
                .andExpect(jsonPath("$.data[0].outcome").value("CHANGED"))
                .andExpect(jsonPath("$.data[0].trigger").value("MANUAL"))
                .andExpect(jsonPath("$.data[0].actorType").value("USER"))
                .andExpect(jsonPath("$.data[0].actorName").value(s.editor().getUsername()));
        // So does the editor on their own task.
        mockMvc.perform(get(history(s.task())).header("Authorization", bearer(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void anotherEditorAndAnonymousCallersCannotReadIt() throws Exception {
        Scene s = scene(TaskStatusCatalog.ASSIGNED);

        // Editor scope: another editor's task answers like a task that does not exist.
        mockMvc.perform(get(history(s.task())).header("Authorization", bearer(s.otherEditor())))
                .andExpect(status().isNotFound());
        // No token, no history: the public share trees have no route to it.
        mockMvc.perform(get(history(s.task()))).andExpect(result ->
                assertTrue(result.getResponse().getStatus() == 401 || result.getResponse().getStatus() == 403));
    }

    @Test
    void aBulkMoveIsRecordedAsBulk() throws Exception {
        Scene s = scene(TaskStatusCatalog.ASSIGNED);

        mockMvc.perform(post("/api/v1/workspaces/" + s.workspace().getId() + "/tasks/bulk/status").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "status", TaskStatusCatalog.IN_PROGRESS,
                                "items", List.of(Map.of("taskId", s.task().getId(), "version", 0))))))
                .andExpect(status().isOk());

        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId());
        assertEquals(1, rows.size());
        assertEquals(TaskStatusHistory.Trigger.BULK, rows.get(0).getTrigger());
        assertEquals(s.admin().getId(), rows.get(0).getChangedByUserId());

        // The origin did not leak: the next plain request is a manual move again.
        mockMvc.perform(patch("/api/v1/tasks/" + s.task().getId() + "/status").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", TaskStatusCatalog.ASSIGNED, "version", 1))))
                .andExpect(status().isOk());
        rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId());
        assertEquals(TaskStatusHistory.Trigger.MANUAL, rows.get(rows.size() - 1).getTrigger());
    }

    @Test
    void aSkippedAutomationIsNeverReadAsHavingEnteredTheStatus() {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        historyRepository.saveAndFlush(TaskStatusHistory.builder().taskId(s.task().getId())
                .fromStatus(TaskStatusCatalog.REVIEW_A2).toStatus(TaskStatusCatalog.REVIEW_A5)
                .outcome(TaskStatusHistory.Outcome.SKIPPED).skipReason(TaskStatusHistory.SkipReason.NOT_PERMITTED)
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON).switchCode(TaskStatusHistory.SwitchCode.T1)
                .actorType(TaskStatusHistory.ActorType.SYSTEM).source(TaskStatusHistory.Source.INTERNAL)
                .createdAt(LocalDateTime.now()).build());

        // ReviewSendPolicy.hasBeenSentToClient and the analytics "last entered" both read through these.
        assertFalse(historyRepository.existsByTaskIdAndToStatus(s.task().getId(), TaskStatusCatalog.REVIEW_A5));
        assertTrue(historyRepository.lastEnteredAt(List.of(s.task().getId()), TaskStatusCatalog.REVIEW_A5).isEmpty());

        historyRepository.saveAndFlush(TaskStatusHistory.builder().taskId(s.task().getId())
                .fromStatus(TaskStatusCatalog.REVIEW_A2).toStatus(TaskStatusCatalog.REVIEW_A5)
                .source(TaskStatusHistory.Source.INTERNAL).createdAt(LocalDateTime.now()).build());
        assertTrue(historyRepository.existsByTaskIdAndToStatus(s.task().getId(), TaskStatusCatalog.REVIEW_A5));
        assertEquals(1, historyRepository.lastEnteredAt(List.of(s.task().getId()), TaskStatusCatalog.REVIEW_A5).size());
    }

    @Test
    void theDatabaseRefusesASkipWithoutAReason() {
        Scene s = scene(TaskStatusCatalog.REVIEW_A3);

        assertThrows(DataIntegrityViolationException.class, () -> historyRepository.saveAndFlush(TaskStatusHistory.builder()
                .taskId(s.task().getId()).fromStatus(TaskStatusCatalog.REVIEW_A3).toStatus(TaskStatusCatalog.REVIEW_A4)
                .outcome(TaskStatusHistory.Outcome.SKIPPED).source(TaskStatusHistory.Source.SYSTEM)
                .createdAt(LocalDateTime.now()).build()));
    }
}
