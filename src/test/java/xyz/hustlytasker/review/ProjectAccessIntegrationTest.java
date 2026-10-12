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
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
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
 * VX-R10 — the project's access check. What it must never do is disagree with the guards: an editor's row has to change
 * when the workspace's own permissions change, and change again once the task has been with the client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ProjectAccessIntegrationTest {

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
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Autowired private xyz.hustlytasker.review.repository.ShareLinkRepository shareLinkRepository;

    private record Scene(Workspace workspace, User admin, User editor, Integer clientId, Task task) {
    }

    private User user() {
        String username = "u_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = user();
        User editor = user();
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(editor.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profile.getId());
        Task task = taskRepository.save(Task.builder().title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.IN_PROGRESS).workspaceId(ws.getId()).clientId(clientId)
                .assigneeId(editor.getId()).value(BigDecimal.ZERO).build());
        return new Scene(ws, admin, editor, clientId, task);
    }

    private String auth(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    /** The answer for one person, whatever order the roster came back in. */
    private static String answer(String userId, String capability) {
        return "$.data.members[?(@.userId=='" + userId + "')].answers[?(@.capability=='" + capability + "')]";
    }

    @Test
    void theCheckFollowsTheWorkspacesOwnPermissionsRatherThanASecondCopyOfThem() throws Exception {
        Scene s = scene();
        String url = "/api/v1/workspaces/" + s.workspace().getId() + "/projects/" + s.clientId() + "/access";
        String withTask = url + "?taskId=" + s.task().getId();

        // Without a task, the per-task rows say so instead of guessing.
        mockMvc.perform(get(url).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath(answer(s.editor().getId(), "OPEN_PROJECT") + ".verdict").value("DENIED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "SEND_TO_CLIENT") + ".verdict").value("NEEDS_TASK"))
                .andExpect(jsonPath(answer(s.admin().getId(), "EDIT_PROJECT") + ".verdict").value("ALLOWED"));

        // Default settings: the editor moves their own task internally, but sending stays with admins.
        mockMvc.perform(get(withTask).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskAssigneeId").value(s.editor().getId()))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".verdict").value("ALLOWED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".reason").value("ASSIGNEE_INTERNAL_ONLY"))
                .andExpect(jsonPath(answer(s.editor().getId(), "SEND_TO_CLIENT") + ".verdict").value("DENIED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "SEND_TO_CLIENT") + ".reason")
                        .value("EXTENDED_PERMISSIONS_OFF"))
                // W4: the same guard the move runs — with no live client link, A5–A7 go through Approve & send (1544).
                .andExpect(jsonPath(answer(s.admin().getId(), "MOVE_TASK") + ".verdict").value("ALLOWED"))
                .andExpect(jsonPath(answer(s.admin().getId(), "MOVE_TASK") + ".reason").value("CLIENT_STATUSES_VIA_SEND"));

        // Extended editor permissions on: the same person, the same task, a different answer.
        workspaceSettingsRepository.save(WorkspaceSettings.builder()
                .workspaceId(s.workspace().getId()).extendedEditorPermissions(true)
                .supervisorReviewEveryRound(true).build());
        mockMvc.perform(get(withTask).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.extendedEditorPermissions").value(true))
                .andExpect(jsonPath(answer(s.editor().getId(), "SEND_TO_CLIENT") + ".verdict").value("ALLOWED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "SEND_TO_CLIENT") + ".reason").value("ASSIGNEE"));

        // Once the task has been with the client, supervisor review takes the send back — and the link stays visible,
        // because it is already out there.
        taskStatusHistoryRepository.save(TaskStatusHistory.builder()
                .taskId(s.task().getId())
                .fromStatus(TaskStatusCatalog.IN_PROGRESS).toStatus(TaskStatusCatalog.REVIEW_A5)
                .changedByUserId(s.admin().getId()).source(TaskStatusHistory.Source.INTERNAL)
                .createdAt(LocalDateTime.now()).build());
        mockMvc.perform(get(withTask).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskSentToClientBefore").value(true))
                .andExpect(jsonPath(answer(s.editor().getId(), "SEND_TO_CLIENT") + ".reason")
                        .value("SUPERVISOR_EVERY_ROUND"))
                .andExpect(jsonPath(answer(s.editor().getId(), "CLIENT_LINK") + ".verdict").value("ALLOWED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "CLIENT_LINK") + ".reason").value("ALREADY_SENT"));
    }

    /**
     * W4 review: the move answer is the guard every manual move runs (menu, drag, bulk, MCP), not a target-only check —
     * T4 locks the editor (AC40), a Quá hạn task is the manager's (§9.2), a task with the client is the admin's (R6), and
     * an admin reaches A5–A7 by hand only with a live client link.
     */
    @Test
    void theMoveAnswerIsTheManualMoveGuardsWithT4TheTasksStatusAndTheClientLink() throws Exception {
        Scene s = scene();
        String withTask = "/api/v1/workspaces/" + s.workspace().getId() + "/projects/" + s.clientId() + "/access?taskId="
                + s.task().getId();

        WorkspaceSettings locked = WorkspaceSettings.defaults(s.workspace().getId());
        locked.setLockStatusForEditors(true);
        workspaceSettingsRepository.save(locked);
        mockMvc.perform(get(withTask).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".verdict").value("DENIED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".reason").value("LOCKED_FOR_EDITORS"))
                .andExpect(jsonPath(answer(s.admin().getId(), "MOVE_TASK") + ".verdict").value("ALLOWED"));

        locked.setLockStatusForEditors(false);
        workspaceSettingsRepository.save(locked);
        jdbc.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.OVERDUE, s.task().getId());
        mockMvc.perform(get(withTask).header("Authorization", auth(s.admin())))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".verdict").value("DENIED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".reason").value("OVERDUE_MANAGER_DECIDES"));

        jdbc.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.REVIEW_A5, s.task().getId());
        mockMvc.perform(get(withTask).header("Authorization", auth(s.admin())))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".verdict").value("DENIED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".reason").value("ADMIN_ONLY_FROM_HERE"));

        // A live client link: the admin's answer is the whole board again.
        jdbc.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.REVIEW_A2, s.task().getId());
        shareLinkRepository.save(xyz.hustlytasker.review.entity.ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).name("CLIENT_BOARD")
                .createdById(s.admin().getId()).build());
        mockMvc.perform(get(withTask).header("Authorization", auth(s.admin())))
                .andExpect(jsonPath(answer(s.admin().getId(), "MOVE_TASK") + ".reason").value("ANY_STATUS"))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".verdict").value("ALLOWED"))
                .andExpect(jsonPath(answer(s.editor().getId(), "MOVE_TASK") + ".reason").value("ASSIGNEE_INTERNAL_ONLY"));
    }

    @Test
    void theCheckIsItselfAnAdminsTool() throws Exception {
        Scene s = scene();
        mockMvc.perform(get("/api/v1/workspaces/" + s.workspace().getId() + "/projects/" + s.clientId() + "/access")
                        .header("Authorization", auth(s.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    @Test
    void aTaskOutsideThisProjectIsNotAnswered() throws Exception {
        Scene a = scene();
        Scene b = scene();
        mockMvc.perform(get("/api/v1/workspaces/" + a.workspace().getId() + "/projects/" + a.clientId()
                        + "/access?taskId=" + b.task().getId())
                        .header("Authorization", auth(a.admin())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
    }
}
