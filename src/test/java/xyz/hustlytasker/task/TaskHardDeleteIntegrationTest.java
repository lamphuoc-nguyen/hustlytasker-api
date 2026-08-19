package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F2 (hard-delete orphan Task cleanup) — với Task THẬT. `WorkspaceHardDeleteIntegrationTest` (F02)
 * không tạo Task nào cả, nên nó chỉ chứng minh xoá Workspace vẫn hoạt động sau khi thêm
 * `eventPublisher.publishEvent(...)`, không chứng minh `TaskEventListener` dọn Task đúng.
 *
 * <p>Bao gồm đúng cái bẫy checklist đã cảnh báo trước (F2 note trong `F04_TASK_LIFECYCLE_CHECKLIST.md`):
 * {@code Rating.taskId} là {@code ON DELETE RESTRICT} — 1 task có Rating không xoá cứng được, và phải
 * KHÔNG chặn việc dọn các task khác cùng workspace (đúng thứ F04-3 vá: bỏ {@code @Transactional} khỏi
 * listener để try/catch per-task cô lập được).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class TaskHardDeleteIntegrationTest {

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

    @Autowired private WorkspaceService workspaceService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Workspace newExpiredWorkspace(String profileId) {
        return workspaceRepository.save(Workspace.builder()
                .name("F2Task_" + UUID.randomUUID()).profileId(profileId).status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(31)).hardDeleteAfter(LocalDateTime.now().minusDays(1)).build());
    }

    private Task newTask(Workspace ws, String status, boolean archived) {
        return taskRepository.save(Task.builder()
                .title("F2 task").workspaceId(ws.getId()).status(status).isArchived(archived).isPenalized(false).version(0).build());
    }

    private void insertRating(String taskId, String staffId) {
        jdbcTemplate.update(
                "INSERT INTO \"Rating\" (id, \"taskId\", \"staffId\", \"creativeQuality\", responsiveness, communication) " +
                        "VALUES (?, ?, ?, 5, 5, 5)",
                UUID.randomUUID().toString(), taskId, staffId);
    }

    @Test
    void hardDeleteRemovesBothArchivedAndNonArchivedTasks() {
        // F04-2: bản đầu dùng findByWorkspaceIdWithFilters (hardcode isArchived=false của B4) nên bỏ
        // sót đúng tập task đã huỷ/lưu trữ — kiểm cả 2 nhánh archived=true VÀ false đều bị xoá.
        Profile profile = profileRepository.save(Profile.builder().name("F2Profile_" + UUID.randomUUID()).build());
        Workspace ws = newExpiredWorkspace(profile.getId());
        Task active = newTask(ws, TaskStatusCatalog.IN_PROGRESS, false);
        Task archived = newTask(ws, TaskStatusCatalog.CANCELLED, true);

        workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(taskRepository.findById(active.getId()).isEmpty(), "task chưa lưu trữ phải bị xoá");
        assertTrue(taskRepository.findById(archived.getId()).isEmpty(), "task đã lưu trữ/đã huỷ CŨNG phải bị xoá — đây chính là F04-2");
        assertTrue(workspaceRepository.findById(ws.getId()).isEmpty());
    }

    @Test
    void aTaskWithARatingBlocksItsOwnDeleteButNotItsSiblings() {
        // F04-3: task có Rating (FK RESTRICT) không xoá được — nhưng KHÔNG được kéo theo việc dọn
        // các task khác trong cùng workspace bị rollback (đúng lý do bỏ @Transactional khỏi listener).
        User staff = userRepository.save(User.builder()
                .username("f2_staff_" + UUID.randomUUID()).email("f2staff@example.com").role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("F2RatingProfile_" + UUID.randomUUID()).build());
        Workspace ws = newExpiredWorkspace(profile.getId());
        Task rated = newTask(ws, TaskStatusCatalog.COMPLETED, false);
        Task clean = newTask(ws, TaskStatusCatalog.IN_PROGRESS, false);
        insertRating(rated.getId(), staff.getId());

        workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(taskRepository.findById(rated.getId()).isPresent(), "task có Rating phải CÒN LẠI (RESTRICT chặn xoá cứng)");
        assertTrue(taskRepository.findById(clean.getId()).isEmpty(), "task sạch bên cạnh vẫn phải bị xoá — 1 task hỏng không được chặn cả workspace");
        assertTrue(workspaceRepository.findById(ws.getId()).isEmpty(), "Workspace vẫn phải bị xoá dù còn 1 task mồ côi — Task.workspaceId là ON DELETE SET NULL");

        Optional<Task> survivor = taskRepository.findById(rated.getId());
        assertNull(survivor.get().getWorkspaceId(), "task còn sống sót phải mồ côi (workspaceId=null) sau khi Workspace cha bị xoá");
    }

    @Test
    void aWorkspaceWithNoTasksIsUnaffectedByTheListener() {
        Profile profile = profileRepository.save(Profile.builder().name("F2EmptyProfile_" + UUID.randomUUID()).build());
        Workspace ws = newExpiredWorkspace(profile.getId());

        int deleted = workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(deleted >= 1);
        assertFalse(workspaceRepository.findById(ws.getId()).isPresent());
    }
}
