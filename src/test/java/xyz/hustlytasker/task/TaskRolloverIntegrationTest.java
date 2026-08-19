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

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F1 (rollover copy) — với Task THẬT, thứ mà `WorkspaceRolloverIntegrationTest` (F02) không có: file
 * đó chỉ gọi rollover trên workspace RỖNG task, nên `tasksCopied=0` ở đó là do không có gì để đếm,
 * không phải bằng chứng cơ chế copy đúng. Bộ test này mới thật sự chạy `TaskEventListener` qua sự
 * kiện `WorkspaceRolledOverEvent`.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskRolloverIntegrationTest {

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
                .username(username).email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private record Source(User admin, Workspace workspace, Profile profile) {
    }

    private Source newSourceWorkspace(int cycleMonth, int cycleYear) {
        User admin = newUser("f1_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F1Profile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("F1Source_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE)
                .cycleMonth(cycleMonth).cycleYear(cycleYear).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        return new Source(admin, workspace, profile);
    }

    private Task newTask(Source src, String title, String status, boolean archived, String assigneeId, String assignedById) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(src.workspace().getId()).profileId(src.profile().getId())
                .status(status).isArchived(archived).isPenalized(false)
                .assigneeId(assigneeId).assignedById(assignedById).version(0).build());
    }

    @Test
    void rolloverCopiesOnlyLiveNonArchivedTasks() throws Exception {
        Source src = newSourceWorkspace(3, 2026);

        Task live = newTask(src, "Đang làm dở", TaskStatusCatalog.IN_PROGRESS, false, src.admin().getId(), src.admin().getId());
        newTask(src, "Đã xong", TaskStatusCatalog.COMPLETED, false, null, null);
        newTask(src, "Đã huỷ", TaskStatusCatalog.CANCELLED, true, null, null);
        newTask(src, "Còn hoạt động nhưng đã lưu trữ", TaskStatusCatalog.IN_PROGRESS, true, null, null);

        var result = mockMvc.perform(post("/api/v1/workspaces/" + src.workspace().getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(src.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasksCopied").value(1))
                .andReturn();

        String newWorkspaceId = result.getResponse().getContentAsString()
                .split("\"newWorkspaceId\":\"")[1].split("\"")[0];

        List<Task> copied = taskRepository.findByWorkspaceId(newWorkspaceId);
        assertEquals(1, copied.size(), "chỉ đúng 1 task (Đang làm dở) được copy — 3 task còn lại (Hoàn tất/Đã huỷ/đã lưu trữ) không được");
        assertEquals(live.getTitle(), copied.get(0).getTitle());
    }

    @Test
    void copiedTaskCarriesAssignedByIdButStartsFreshOtherwise() throws Exception {
        // F04-7: assignedById phải được mang theo, nếu không mọi notification TASK_STARTED/
        // TASK_DELIVERED của task copy sang tháng mới sẽ câm lặng vĩnh viễn (đều gated trên field này).
        // claimedAt CỐ Ý không copy — task ở tháng mới chưa ai "vừa nhận" nó.
        Source src = newSourceWorkspace(4, 2026);
        newTask(src, "Task có assignee", TaskStatusCatalog.IN_PROGRESS, false, src.admin().getId(), src.admin().getId());

        var result = mockMvc.perform(post("/api/v1/workspaces/" + src.workspace().getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(src.admin())))
                .andExpect(status().isOk())
                .andReturn();

        String newWorkspaceId = result.getResponse().getContentAsString()
                .split("\"newWorkspaceId\":\"")[1].split("\"")[0];
        Task copied = taskRepository.findByWorkspaceId(newWorkspaceId).get(0);

        assertEquals(src.admin().getId(), copied.getAssignedById());
        assertNull(copied.getClaimedAt(), "claimedAt không được kế thừa sang task mới");
        assertEquals(0, copied.getVersion(), "task copy phải bắt đầu ở version=0, không kế thừa version cũ");
    }

    @Test
    void sourceWorkspaceKeepsItsOwnTasksAfterRollover() throws Exception {
        // Rollover COPY, không MOVE — task nguồn vẫn phải còn nguyên trong workspace cũ.
        Source src = newSourceWorkspace(5, 2026);
        newTask(src, "Task nguồn", TaskStatusCatalog.IN_PROGRESS, false, null, null);

        mockMvc.perform(post("/api/v1/workspaces/" + src.workspace().getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(src.admin())))
                .andExpect(status().isOk());

        List<Task> stillInSource = taskRepository.findByWorkspaceId(src.workspace().getId());
        assertEquals(1, stillInSource.size());
        assertTrue(stillInSource.get(0).getId() != null);
    }
}
