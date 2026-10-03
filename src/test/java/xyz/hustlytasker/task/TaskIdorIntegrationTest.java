package xyz.hustlytasker.task;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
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

import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * G3: MockMvc-level IDOR integration tests cho mọi endpoint {taskId} và {workspaceId} trong Task module.
 * Xác thực thuộc tính bảo mật IDOR-generic: Một user lạ gọi endpoint với id hợp lệ của workspace khác
 * hoặc UUID ngẫu nhiên đều nhận về cùng 1 phản hồi giống hệt nhau (byte-identical) để triệt tiêu oracle rò rỉ thông tin.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskIdorIntegrationTest {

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
    @Autowired private ObjectMapper objectMapper;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username)
                .email(username + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    @Test
    void taskEndpoints_foreignTaskIdVsRandomUuid_returnsSameGeneric404Response() throws Exception {
        // Tạo intruder
        User intruder = newUser("intruder_" + UUID.randomUUID());
        Profile profileIntruder = profileRepository.save(Profile.builder().name("IntruderProfile_" + UUID.randomUUID()).build());
        Workspace wsIntruder = workspaceRepository.save(Workspace.builder()
                .name("IntruderWS_" + UUID.randomUUID()).profileId(profileIntruder.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(intruder.getId()).workspaceId(wsIntruder.getId()).role(WorkspaceRole.ADMIN).build());

        // Tạo victim và task
        User victim = newUser("victim_" + UUID.randomUUID());
        Profile profileVictim = profileRepository.save(Profile.builder().name("VictimProfile_" + UUID.randomUUID()).build());
        Workspace wsVictim = workspaceRepository.save(Workspace.builder()
                .name("VictimWS_" + UUID.randomUUID()).profileId(profileVictim.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(victim.getId()).workspaceId(wsVictim.getId()).role(WorkspaceRole.ADMIN).build());

        Task victimTask = taskRepository.save(Task.builder()
                .title("Victim task")
                .workspaceId(wsVictim.getId())
                .profileId(profileVictim.getId())
                .status(TaskStatusCatalog.ASSIGNED)
                .isArchived(false)
                .isPenalized(false)
                .version(0)
                .build());

        String foreignTaskId = victimTask.getId();
        String randomTaskId = UUID.randomUUID().toString();
        String token = bearerFor(intruder);

        // A. GET /api/v1/tasks/{taskId} (minRole = MEMBER+)
        verifyIdorProtection(
                get("/api/v1/tasks/" + foreignTaskId).header("Authorization", token),
                get("/api/v1/tasks/" + randomTaskId).header("Authorization", token),
                404, 1125
        );

        // B. PATCH /api/v1/tasks/{taskId} (minRole = ADMIN+)
        String updateBody = objectMapper.writeValueAsString(Map.of("title", "Updated title", "version", 0));
        verifyIdorProtection(
                patch("/api/v1/tasks/" + foreignTaskId)
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(updateBody),
                patch("/api/v1/tasks/" + randomTaskId)
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(updateBody),
                404, 1125
        );

        // C. PATCH /api/v1/tasks/{taskId}/assignee (minRole = ADMIN+)
        String assignBody = objectMapper.writeValueAsString(Map.of("assigneeId", victim.getId(), "version", 0));
        verifyIdorProtection(
                patch("/api/v1/tasks/" + foreignTaskId + "/assignee")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(assignBody),
                patch("/api/v1/tasks/" + randomTaskId + "/assignee")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(assignBody),
                404, 1125
        );

        // D. DELETE /api/v1/tasks/{taskId}/assignee (minRole = ADMIN+)
        verifyIdorProtection(
                delete("/api/v1/tasks/" + foreignTaskId + "/assignee")
                        .with(csrf())
                        .header("Authorization", token)
                        .param("version", "0"),
                delete("/api/v1/tasks/" + randomTaskId + "/assignee")
                        .with(csrf())
                        .header("Authorization", token)
                        .param("version", "0"),
                404, 1125
        );

        // E. PATCH /api/v1/tasks/{taskId}/status (minRole = MEMBER+)
        String statusBody = objectMapper.writeValueAsString(Map.of("status", TaskStatusCatalog.IN_PROGRESS, "version", 0));
        verifyIdorProtection(
                patch("/api/v1/tasks/" + foreignTaskId + "/status")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(statusBody),
                patch("/api/v1/tasks/" + randomTaskId + "/status")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(statusBody),
                404, 1125
        );

        // F. POST /api/v1/tasks/{taskId}/restore (minRole = ADMIN+)
        verifyIdorProtection(
                post("/api/v1/tasks/" + foreignTaskId + "/restore")
                        .with(csrf())
                        .header("Authorization", token)
                        .param("version", "0"),
                post("/api/v1/tasks/" + randomTaskId + "/restore")
                        .with(csrf())
                        .header("Authorization", token)
                        .param("version", "0"),
                404, 1125
        );

        // G. POST /api/v1/tasks/{taskId}/raw-footage (minRole = ADMIN+)
        String rawFootageBody = objectMapper.writeValueAsString(Map.of(
                "manualGraph", Map.of("nodes", java.util.List.of(Map.of("id", "n1"))),
                "sourceFolderUrl", "https://google.com"
        ));
        verifyIdorProtection(
                post("/api/v1/tasks/" + foreignTaskId + "/raw-footage")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(rawFootageBody),
                post("/api/v1/tasks/" + randomTaskId + "/raw-footage")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(rawFootageBody),
                404, 1125
        );
    }

    @Test
    void workspaceEndpoints_foreignWorkspaceIdVsRandomUuid_returnsSameGeneric403Response() throws Exception {
        // Tạo intruder
        User intruder = newUser("intruder_ws_" + UUID.randomUUID());
        Profile profileIntruder = profileRepository.save(Profile.builder().name("IntruderWsProfile_" + UUID.randomUUID()).build());
        Workspace wsIntruder = workspaceRepository.save(Workspace.builder()
                .name("IntruderWS_" + UUID.randomUUID()).profileId(profileIntruder.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(intruder.getId()).workspaceId(wsIntruder.getId()).role(WorkspaceRole.ADMIN).build());

        // Tạo victim
        User victim = newUser("victim_ws_" + UUID.randomUUID());
        Profile profileVictim = profileRepository.save(Profile.builder().name("VictimWsProfile_" + UUID.randomUUID()).build());
        Workspace wsVictim = workspaceRepository.save(Workspace.builder()
                .name("VictimWS_" + UUID.randomUUID()).profileId(profileVictim.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(victim.getId()).workspaceId(wsVictim.getId()).role(WorkspaceRole.ADMIN).build());

        String foreignWorkspaceId = wsVictim.getId();
        String randomWorkspaceId = UUID.randomUUID().toString();
        String token = bearerFor(intruder);

        // A. POST /api/v1/workspaces/{workspaceId}/tasks (verifyWorkspaceAccess -> WORKSPACE_ACCESS_DENIED)
        String createTaskBody = objectMapper.writeValueAsString(Map.of("title", "New task"));
        verifyIdorProtection(
                post("/api/v1/workspaces/" + foreignWorkspaceId + "/tasks")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(createTaskBody),
                post("/api/v1/workspaces/" + randomWorkspaceId + "/tasks")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(createTaskBody),
                403, 1103
        );

        // B. POST /api/v1/workspaces/{workspaceId}/tasks/batch (verifyWorkspaceAccess -> WORKSPACE_ACCESS_DENIED)
        String batchBody = objectMapper.writeValueAsString(Map.of(
                "rows", java.util.List.of(Map.of("title", "Batch task")),
                "skipInvalid", true
        ));
        verifyIdorProtection(
                post("/api/v1/workspaces/" + foreignWorkspaceId + "/tasks/batch")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(batchBody),
                post("/api/v1/workspaces/" + randomWorkspaceId + "/tasks/batch")
                        .with(csrf())
                        .header("Authorization", token)
                        .contentType("application/json")
                        .content(batchBody),
                403, 1103
        );

        // C. GET /api/v1/workspaces/{workspaceId}/tasks (verifyWorkspaceAccess -> WORKSPACE_ACCESS_DENIED)
        verifyIdorProtection(
                get("/api/v1/workspaces/" + foreignWorkspaceId + "/tasks").header("Authorization", token),
                get("/api/v1/workspaces/" + randomWorkspaceId + "/tasks").header("Authorization", token),
                403, 1103
        );

        // D. GET /api/v1/workspaces/{workspaceId}/tasks/cancelled (verifyWorkspaceAccess -> WORKSPACE_ACCESS_DENIED)
        verifyIdorProtection(
                get("/api/v1/workspaces/" + foreignWorkspaceId + "/tasks/cancelled").header("Authorization", token),
                get("/api/v1/workspaces/" + randomWorkspaceId + "/tasks/cancelled").header("Authorization", token),
                403, 1103
        );
    }

    /**
     * Editor scope: inside their own workspace a MEMBER sees only the tasks assigned to them plus the marketplace pool.
     * Another editor's task answers byte-for-byte like a task that doesn't exist — on the task and on its comments — and
     * the task list holds only their own tasks whatever assignee filter they send.
     */
    @Test
    void editorScope_anotherEditorsTaskIsIndistinguishableFromAMissingOne_andTheListHoldsOnlyTheirOwn() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("ScopeProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("ScopeWS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser("scope_admin_" + UUID.randomUUID());
        User editor = newUser("scope_editor_" + UUID.randomUUID());
        User colleague = newUser("scope_colleague_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(colleague.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        Task mine = scopedTask(ws, editor.getId(), TaskStatusCatalog.IN_PROGRESS);
        Task theirs = scopedTask(ws, colleague.getId(), TaskStatusCatalog.IN_PROGRESS);
        Task pooled = scopedTask(ws, null, TaskStatusCatalog.WAITING_FOR_ASSIGN);
        String token = bearerFor(editor);
        String random = UUID.randomUUID().toString();

        verifyIdorProtection(
                get("/api/v1/tasks/" + theirs.getId()).header("Authorization", token),
                get("/api/v1/tasks/" + random).header("Authorization", token),
                404, 1125);
        verifyIdorProtection(
                get("/api/v1/tasks/" + theirs.getId() + "/comments").header("Authorization", token),
                get("/api/v1/tasks/" + random + "/comments").header("Authorization", token),
                404, 1125);
        String commentBody = objectMapper.writeValueAsString(Map.of("body", "peek", "visibility", "INTERNAL"));
        verifyIdorProtection(
                post("/api/v1/tasks/" + theirs.getId() + "/comments").with(csrf()).header("Authorization", token)
                        .contentType("application/json").content(commentBody),
                post("/api/v1/tasks/" + random + "/comments").with(csrf()).header("Authorization", token)
                        .contentType("application/json").content(commentBody),
                404, 1125);
        // Their own task and the pool stay open.
        mockMvc.perform(get("/api/v1/tasks/" + mine.getId()).header("Authorization", token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/tasks/" + pooled.getId()).header("Authorization", token)).andExpect(status().isOk());

        // The list: only their own tasks, whichever assignee they ask for.
        String list = "/api/v1/workspaces/" + ws.getId() + "/tasks";
        Assertions.assertEquals(java.util.Set.of(mine.getId()), listedIds(get(list).header("Authorization", token)));
        Assertions.assertEquals(java.util.Set.of(mine.getId()),
                listedIds(get(list).param("assigneeId", colleague.getId()).header("Authorization", token)));
        Assertions.assertEquals(java.util.Set.of(mine.getId()), listedIds(get(list)
                .param("assigneeIds", colleague.getId()).param("assigneeIds", "UNASSIGNED").header("Authorization", token)));
        // An admin still sees the whole workspace.
        Assertions.assertEquals(java.util.Set.of(mine.getId(), theirs.getId(), pooled.getId()),
                listedIds(get(list).header("Authorization", bearerFor(admin))));
    }

    private Task scopedTask(Workspace ws, String assigneeId, String status) {
        return taskRepository.save(Task.builder()
                .title("Scoped " + UUID.randomUUID())
                .workspaceId(ws.getId())
                .profileId(ws.getProfileId())
                .assigneeId(assigneeId)
                .status(status)
                .isArchived(false)
                .isPenalized(false)
                .version(0)
                .build());
    }

    private java.util.Set<String> listedIds(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        String body = mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        java.util.Set<String> ids = new java.util.HashSet<>();
        objectMapper.readTree(body).path("data").path("content").forEach(n -> ids.add(n.path("id").asString()));
        return ids;
    }

    private void verifyIdorProtection(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder requestForForeign,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder requestForRandom,
            int expectedHttpStatus,
            int expectedErrorCode
    ) throws Exception {
        var resultForeign = mockMvc.perform(requestForForeign)
                .andExpect(status().is(expectedHttpStatus))
                .andReturn();
        var resultRandom = mockMvc.perform(requestForRandom)
                .andExpect(status().is(expectedHttpStatus))
                .andReturn();

        String contentForeign = resultForeign.getResponse().getContentAsString();
        String contentRandom = resultRandom.getResponse().getContentAsString();

        // 1. Phải chứa đúng ErrorCode mong đợi
        Assertions.assertTrue(contentForeign.contains("\"code\":" + expectedErrorCode),
                "Phản hồi phải chứa mã lỗi " + expectedErrorCode + " nhưng nhận được: " + contentForeign);

        // 2. Phải giống hệt nhau từng byte để loại bỏ oracle rò rỉ
        Assertions.assertEquals(contentForeign, contentRandom,
                "Phản hồi khi dùng ID ngoại lai và ID ngẫu nhiên phải giống hệt nhau từng byte.");
    }
}
