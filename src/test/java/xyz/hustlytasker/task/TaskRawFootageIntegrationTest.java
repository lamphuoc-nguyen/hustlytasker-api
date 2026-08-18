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
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskRawFootage;
import xyz.hustlytasker.task.repository.TaskRawFootageRepository;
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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B3 (A9) — chứng minh điều mà {@code TaskRawFootageTest} (Mockito) KHÔNG thể chứng minh: cột
 * {@code manualGraph} là jsonb thật trên Postgres thật, và {@code TaskRawFootage_taskId_key} là
 * UNIQUE INDEX thật ở DB, không phải giả định trong đầu người viết mapping. A9 của checklist bắt
 * buộc đúng loại test này trước khi tin tưởng {@code @JdbcTypeCode(SqlTypes.JSON)} + {@code String}.
 *
 * <p>⚠️ Cần Docker (Testcontainers Postgres + Redis) — phiên viết bộ test này KHÔNG chạy được nó
 * (daemon Docker không bật), chỉ `mvn compile` xác nhận biên dịch sạch. Chạy thật trước khi coi B3
 * là xong theo đúng nghĩa A9 yêu cầu.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskRawFootageIntegrationTest {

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
    @Autowired private TaskRawFootageRepository taskRawFootageRepository;
    @Autowired private ObjectMapper objectMapper;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    /** ADMIN của 1 workspace ACTIVE mới, kèm 1 Task IN_PROGRESS bên trong — fixture dùng chung cho cả file. */
    private record Fixture(User admin, String workspaceId, String taskId) {
    }

    private Fixture newFixtureWithAdmin() {
        User admin = newUser("rf_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("RawFootageProfile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 - " + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        Task task = taskRepository.save(Task.builder()
                .title("Dựng video A").workspaceId(workspace.getId()).profileId(profile.getId())
                .status(TaskStatusCatalog.IN_PROGRESS).isArchived(false).isPenalized(false).version(0).build());
        return new Fixture(admin, workspace.getId(), task.getId());
    }

    @Test
    void manualGraphRoundTripsThroughRealPostgresJsonb() throws Exception {
        Fixture fx = newFixtureWithAdmin();

        // Cấu trúc lồng nhau nhiều tầng — đúng thứ mà A9 lo ngại nếu mapping String/jsonb sai:
        // list trong map trong list, số + chuỗi + boolean trộn lẫn.
        Map<String, Object> graph = Map.of(
                "nodes", List.of(
                        Map.of("id", "n1", "type", "hook", "depth", 2, "active", true),
                        Map.of("id", "n2", "type", "body", "tags", List.of("intro", "hook"))),
                "edges", List.of(Map.of("from", "n1", "to", "n2", "weight", 0.75)));

        String body = objectMapper.writeValueAsString(Map.of("manualGraph", graph, "sourceFolderUrl", "https://drive/folder-x"));

        mockMvc.perform(post("/api/v1/tasks/" + fx.taskId() + "/raw-footage")
                        .with(csrf())
                        .header("Authorization", bearerFor(fx.admin()))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskId").value(fx.taskId()))
                .andExpect(jsonPath("$.data.manualGraph.edges[0].weight").value(0.75));

        // Đọc lại TRỰC TIẾP từ Postgres qua repository — không qua service/response DTO — để chứng
        // minh chính cột jsonb, không phải tầng service, giữ đúng cấu trúc.
        TaskRawFootage stored = taskRawFootageRepository.findByTaskId(fx.taskId()).orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> reloaded = objectMapper.readValue(stored.getManualGraph(), Map.class);
        assertEquals(graph, reloaded, "jsonb lồng nhau phải round-trip nguyên vẹn qua Postgres thật");
    }

    @Test
    void secondSaveUpdatesTheSameRowEnforcedByTheRealUniqueIndex() throws Exception {
        // Unit test (Mockito) không thể chứng minh điều này — UNIQUE INDEX "TaskRawFootage_taskId_key"
        // là ràng buộc THẬT ở Postgres, mock repository không có khái niệm ràng buộc DB.
        Fixture fx = newFixtureWithAdmin();

        mockMvc.perform(post("/api/v1/tasks/" + fx.taskId() + "/raw-footage")
                        .with(csrf()).header("Authorization", bearerFor(fx.admin()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("manualGraph", Map.of("v", 1)))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/tasks/" + fx.taskId() + "/raw-footage")
                        .with(csrf()).header("Authorization", bearerFor(fx.admin()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("manualGraph", Map.of("v", 2)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.manualGraph.v").value(2));

        assertEquals(1, taskRawFootageRepository.findAll().stream()
                        .filter(rf -> rf.getTaskId().equals(fx.taskId())).count(),
                "gọi B3 lần 2 phải GHI ĐÈ, không tạo thêm row (vi phạm UNIQUE INDEX nếu insert)");
    }

    @Test
    void emptyManualGraphIsRejectedWithTheDedicatedErrorCode() throws Exception {
        Fixture fx = newFixtureWithAdmin();

        mockMvc.perform(post("/api/v1/tasks/" + fx.taskId() + "/raw-footage")
                        .with(csrf()).header("Authorization", bearerFor(fx.admin()))
                        .contentType("application/json")
                        .content("{\"manualGraph\":{}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1137));

        assertTrue(taskRawFootageRepository.findByTaskId(fx.taskId()).isEmpty());
    }

    @Test
    void nonAdminMemberIsForbidden() throws Exception {
        Fixture fx = newFixtureWithAdmin();
        User editor = newUser("rf_editor_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(fx.workspaceId()).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(post("/api/v1/tasks/" + fx.taskId() + "/raw-footage")
                        .with(csrf()).header("Authorization", bearerFor(editor))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("manualGraph", Map.of("v", 1)))))
                .andExpect(status().isForbidden());
    }
}
