package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec v2 §11 (W5-A) end to end on Postgres — the staff notices of the task module's own paths (the status menu, a drag,
 * the guided buttons) through the ONE staff-notice path: written after commit with the task to open, email through the
 * notification email gate, the agency matrix deciding switchable rows, and the four general rules — 11-G1 never the actor,
 * 11-G2 one row per person per event, 11-G3 a failing notice never fails the move, 11-G4 English texts.
 * (Bulk and MCP completions: TaskBulkIntegrationTest / McpWriteToolsIntegrationTest; the review page's paths:
 * ReviewTaskActionsIntegrationTest.)
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class StaffNoticesIntegrationTest {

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

    // 11-G3: the real gate, made to fail on demand for one recipient.
    @MockitoSpyBean
    private NotificationEmailGate notificationEmailGate;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private AgencyNotificationDefaults agencyNotificationDefaults;

    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 18, 0);

    private record Scene(Profile profile, Workspace workspace, User admin, User editor, Task task) {
    }

    // ============================================================================================ 11-11 + 11-G1

    /**
     * 11-11 / AC16 on the status menu: the editor's "Congratulations" carries the wage, in-app + email (the gate claimed the
     * row), with the task to open; the admin who completed it is told nothing (11-G1).
     */
    @Test
    void completingFromTheMenuSendsTheEditorTheirWageByAppAndEmail_11_11() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5, s0 -> s0.wageVND(new BigDecimal("2500000")));

        move(s.admin(), s.task(), TaskStatusCatalog.COMPLETED, null).andExpect(status().isOk());

        awaitUntil("the editor is told", () -> titled(s.editor(), "Task completed").size() == 1);
        Notification done = titled(s.editor(), "Task completed").get(0);
        assertEquals(s.task().getId(), done.getTaskId());
        assertEquals(s.admin().getId(), done.getActorId());
        assertTrue(done.getBody().contains("Your wage for this task: 2,500,000 VND."), done.getBody());
        assertNotNull(done.getEmailSentAt(), "11-11: the wage goes by email");
        assertTrue(rowsAbout(s.admin(), s.task()).isEmpty(), "11-G1: never the admin who completed it");
    }

    /** 11-G1: an admin completing a task assigned to themselves — nobody is told. */
    @Test
    void anAdminCompletingTheirOwnTaskIsNotToldAboutIt_11G1() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, b -> b);
        Task own = taskRepository.save(Task.builder().title("Own_" + UUID.randomUUID()).workspaceId(s.workspace().getId())
                .profileId(s.profile().getId()).status(TaskStatusCatalog.REVIEW_A2).kind(TaskKind.MEDIA)
                .assigneeId(s.admin().getId()).assignedById(s.admin().getId()).value(BigDecimal.ZERO)
                .wageVND(new BigDecimal("100000")).isArchived(false).isPenalized(false).version(0).build());

        move(s.admin(), own, TaskStatusCatalog.COMPLETED, null).andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.COMPLETED, reload(own).getStatus());
        Thread.sleep(200);
        assertTrue(notificationRepository.findAll().stream().noneMatch(n -> own.getId().equals(n.getTaskId())));
    }

    // ============================================================================================ AC6 / 11-4, 11-5

    /** AC6 / 11-4: an admin closes the internal feedback by hand (A2 → A3) — the editor, in-app + email. */
    @Test
    void anAdminsMoveIntoA3TellsTheEditorByAppAndEmail_AC6() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, b -> b);

        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A3, "DRAG").andExpect(status().isOk());

        awaitUntil("the editor is told", () -> titled(s.editor(), "Internal feedback is ready to fix").size() == 1);
        Notification told = titled(s.editor(), "Internal feedback is ready to fix").get(0);
        assertEquals(s.task().getId(), told.getTaskId());
        assertNotNull(told.getEmailSentAt(), "AC6: the editor receives an email");
        assertTrue(told.getBody().contains("Confirm fix done"), told.getBody());
    }

    /**
     * 11-5: the editor presses Confirm fix done on their document task (A3 → A4; an editor's drag out of a fix round is
     * refused — W4) — the manager, in-app + email; the editor (actor) nothing.
     */
    @Test
    void theEditorsOwnFixConfirmationTellsTheManagerByAppAndEmail_11_5() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A3, b -> b.kind(TaskKind.DOCUMENT));

        guided(s.editor(), s.task(), "confirm-fix").andExpect(status().isOk());

        awaitUntil("the manager is told", () -> titled(s.admin(), "Internal feedback fixed").size() == 1);
        assertNotNull(titled(s.admin(), "Internal feedback fixed").get(0).getEmailSentAt(), "11-5: App + email");
        assertTrue(rowsAbout(s.editor(), s.task()).isEmpty(), "11-G1: never the editor who moved it");
    }

    // ============================================================================================ 11-G2

    /**
     * 11-G2: the task's editor is also its manager (an admin who assigned it to themselves). Another admin confirms the fix
     * for them (A3 → A4): the editor would hear "status changed" and the manager "fix confirmed" — one person, one row.
     */
    @Test
    void anEditorWhoIsAlsoTheManagerGetsOneRowPerMove_11G2() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A3, b -> b);
        User both = newUser("both");
        member(s.workspace(), both, WorkspaceRole.ADMIN);
        Task task = taskRepository.save(Task.builder().title("Both_" + UUID.randomUUID()).workspaceId(s.workspace().getId())
                .profileId(s.profile().getId()).status(TaskStatusCatalog.REVIEW_A3).kind(TaskKind.MEDIA)
                .assigneeId(both.getId()).assignedById(both.getId()).deadline(DEADLINE).value(BigDecimal.ZERO)
                .isArchived(false).isPenalized(false).version(0).build());

        move(s.admin(), task, TaskStatusCatalog.REVIEW_A4, null).andExpect(status().isOk());

        awaitUntil("the editor-manager is told", () -> rowsAbout(both, task).size() == 1);
        Thread.sleep(200);
        assertEquals(1, rowsAbout(both, task).size(), () -> rowsAbout(both, task).toString());
    }

    // ============================================================================================ 11-G3

    /**
     * 11-G3 / §15: the email of one recipient blows up — the move still succeeds, that recipient keeps their in-app row, and
     * the other manager gets theirs with the email.
     */
    @Test
    void aFailingEmailNeverFailsTheMoveNorCostsAnyoneTheirNotice_11G3() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A3, b -> b.assignedById(null).kind(TaskKind.DOCUMENT));
        User otherAdmin = newUser("other_admin");
        member(s.workspace(), otherAdmin, WorkspaceRole.ADMIN);
        doThrow(new IllegalStateException("mail relay down")).when(notificationEmailGate)
                .maybeSend(argThat((Notification n) -> n != null && s.admin().getId().equals(n.getUserId())));

        guided(s.editor(), s.task(), "confirm-fix").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A4));

        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(s.task()).getStatus());
        awaitUntil("both managers have their row", () -> titled(s.admin(), "Internal feedback fixed").size() == 1
                && titled(otherAdmin, "Internal feedback fixed").size() == 1);
        assertNull(titled(s.admin(), "Internal feedback fixed").get(0).getEmailSentAt(), "its email failed");
        assertNotNull(titled(otherAdmin, "Internal feedback fixed").get(0).getEmailSentAt());
    }

    // ============================================================================================ VX-E18 matrix

    /** W5-A: "Editor started the task" is a switchable matrix row — an agency that turned its in-app cell off hears nothing. */
    @Test
    void theAgencyMatrixCanSilenceTheStartNotice() throws Exception {
        Scene s = scene(TaskStatusCatalog.ASSIGNED, b -> b);
        guided(s.editor(), s.task(), "start").andExpect(status().isOk());
        awaitUntil("the manager is told", () -> titled(s.admin(), "Editor started the task").size() == 1);

        Scene quiet = scene(TaskStatusCatalog.ASSIGNED, b -> b);
        agencyNotificationDefaults.save(quiet.profile().getId(), quiet.admin().getId(),
                Map.of(AgencyNotificationEvent.TASK_STARTED, Map.of(AgencyNotificationChannel.IN_APP, false)));
        guided(quiet.editor(), quiet.task(), "start").andExpect(status().isOk());
        Thread.sleep(300);
        assertTrue(titled(quiet.admin(), "Editor started the task").isEmpty());
    }

    // ============================================================================================ helpers

    private Scene scene(String status, java.util.function.UnaryOperator<Task.TaskBuilder> customize) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser("admin");
        User editor = newUser("editor");
        member(ws, admin, WorkspaceRole.ADMIN);
        member(ws, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(customize.apply(Task.builder().title("Cut_" + UUID.randomUUID())
                .workspaceId(ws.getId()).profileId(profile.getId()).status(status).kind(TaskKind.MEDIA)
                .assigneeId(editor.getId()).assignedById(admin.getId()).deadline(DEADLINE).value(BigDecimal.ZERO)
                .isArchived(false).isPenalized(false).version(0)).build());
        return new Scene(profile, ws, admin, editor, task);
    }

    private ResultActions move(User user, Task task, String status, String via) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("status", status);
        body.put("version", reload(task).getVersion());
        if (via != null) {
            body.put("via", via);
        }
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions guided(User user, Task task, String button) throws Exception {
        return mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/" + button).with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("version", reload(task).getVersion()))));
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private List<Notification> titled(User user, String title) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && title.equals(n.getTitle()))
                .toList();
    }

    private List<Notification> rowsAbout(User user, Task task) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && task.getId().equals(n.getTaskId())
                        && n.getType() != NotificationType.TASK_ASSIGNED)
                .toList();
    }

    /** Notices are written after commit, each in its own transaction — wait a little rather than race it. */
    private void awaitUntil(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("timed out waiting for: " + what);
            }
            Thread.sleep(50);
        }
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
}
