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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ưu tiên 2 (audit F05 2026-08-19): xác nhận end-to-end, qua endpoint thật, rằng {@code WHERE
 * workspaceId} của {@code findByWorkspaceIdWithFilters} thật sự chặn dữ liệu xuyên tenant — không
 * chỉ chứng minh bằng reflection ({@code WorkspaceScopedRepositoryTest}) mà còn bằng một request
 * HTTP thật đi qua toàn bộ filter chain + Hibernate + Postgres.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskWorkspaceScopingIntegrationTest {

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

    private Workspace newWorkspace(String name) {
        Profile profile = profileRepository.save(Profile.builder().name(name + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(name + "_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    @Test
    void listingTasksInWorkspaceA_neverReturnsWorkspaceBsTasks() throws Exception {
        Workspace workspaceA = newWorkspace("WSA");
        Workspace workspaceB = newWorkspace("WSB");

        User memberOfA = newUser("memberA_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(memberOfA.getId()).workspaceId(workspaceA.getId()).role(WorkspaceRole.ADMIN).build());

        // Không cần member ở B — chỉ cần B tồn tại và có task, để chứng minh nó không rò sang.
        Task taskInA = taskRepository.save(Task.builder()
                .title("Task riêng của A")
                .workspaceId(workspaceA.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .isArchived(false)
                .isPenalized(false)
                .version(0)
                .build());

        Task taskInB = taskRepository.save(Task.builder()
                .title("Task riêng của B — KHÔNG được lộ sang A")
                .workspaceId(workspaceB.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .isArchived(false)
                .isPenalized(false)
                .version(0)
                .build());

        mockMvc.perform(get("/api/v1/workspaces/" + workspaceA.getId() + "/tasks")
                        .header("Authorization", bearerFor(memberOfA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].id").value(taskInA.getId()))
                .andExpect(jsonPath("$.data.content[0].title").value("Task riêng của A"));

        // Khẳng định lại bằng repository trực tiếp: taskInB thật sự tồn tại (không phải do save() lỗi
        // khiến bài test "xanh giả" vì B rỗng sẵn từ đầu).
        org.junit.jupiter.api.Assertions.assertTrue(taskRepository.findById(taskInB.getId()).isPresent());
    }

    @Test
    void hardDeletingWorkspaceB_neverTouchesWorkspaceAsTasks() {
        // R4/R5 (audit F05 §3): xác nhận chiều ngược lại của cùng ranh giới — thao tác bulk trên B
        // (F2 hard-delete dùng findByWorkspaceId) không đụng tới task của A.
        Workspace workspaceA = newWorkspace("WSA2");
        Workspace workspaceB = newWorkspace("WSB2");

        Task taskInA = taskRepository.save(Task.builder()
                .title("A2 sống sót")
                .workspaceId(workspaceA.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .isArchived(false)
                .isPenalized(false)
                .version(0)
                .build());
        Task taskInB = taskRepository.save(Task.builder()
                .title("B2 sẽ bị xoá")
                .workspaceId(workspaceB.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .isArchived(false)
                .isPenalized(false)
                .version(0)
                .build());

        var tasksOfB = taskRepository.findByWorkspaceId(workspaceB.getId());
        org.junit.jupiter.api.Assertions.assertEquals(1, tasksOfB.size());
        taskRepository.deleteAll(tasksOfB);

        org.junit.jupiter.api.Assertions.assertTrue(taskRepository.findById(taskInA.getId()).isPresent());
        org.junit.jupiter.api.Assertions.assertTrue(taskRepository.findById(taskInB.getId()).isEmpty());
    }
}
