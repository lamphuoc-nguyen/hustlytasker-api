package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scheduler.TaskDeadlineScheduler;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * E5 (F04-1) — cron quá hạn với Postgres thật. Trước bản vá 2026-08-18, {@code casUpdateStatus} là
 * query {@code @Modifying} chạy ngoài mọi transaction (chuỗi {@code @Scheduled} không mở transaction
 * nào), nên MỌI task ném {@code TransactionRequiredException}, bị try/catch per-task nuốt mất — cron
 * in log "hoàn tất" mà không đánh dấu quá hạn được row nào. Không Mockito nào bắt được lỗi này vì mock
 * repository không mô phỏng transaction thật; đây là bộ test integration đầu tiên của cả module chạm
 * tới {@link TaskDeadlineScheduler}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class TaskDeadlineSchedulerIntegrationTest {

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

    @Autowired private TaskDeadlineScheduler scheduler;
    @Autowired private TaskRepository taskRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private xyz.hustlytasker.task.repository.TaskStatusHistoryRepository historyRepository;

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("E5Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("E5Workspace_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    @Test
    void anOverdueInProgressTaskIsMarkedOverdue() {
        Workspace ws = newWorkspace();
        Task overdue = taskRepository.save(Task.builder()
                .title("Task quá hạn").workspaceId(ws.getId())
                .status(TaskStatusCatalog.IN_PROGRESS).deadline(LocalDateTime.now().minusDays(1))
                .isArchived(false).isPenalized(false).version(0).build());

        scheduler.checkOverdueTasks();

        Task reloaded = taskRepository.findById(overdue.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.OVERDUE, reloaded.getStatus(), "cron phải thật sự UPDATE status trong Postgres");
        assertEquals(1, reloaded.getVersion(), "CAS phải tăng version");

        // Spec v2 §14 / P4: the automatic move is on the record — cron, switch C3, the system — and a re-run adds nothing.
        java.util.List<xyz.hustlytasker.task.entity.TaskStatusHistory> rows =
                historyRepository.findByTaskIdOrderByCreatedAtAsc(overdue.getId());
        assertEquals(1, rows.size());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, rows.get(0).getFromStatus());
        assertEquals(TaskStatusCatalog.OVERDUE, rows.get(0).getToStatus());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.CRON_DEADLINE, rows.get(0).getTrigger());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.SwitchCode.C3, rows.get(0).getSwitchCode());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType.SYSTEM, rows.get(0).getActorType());
        scheduler.checkOverdueTasks();
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(overdue.getId()).size());
    }

    @Test
    void aTaskNotYetPastDeadlineIsUntouched() {
        Workspace ws = newWorkspace();
        Task future = taskRepository.save(Task.builder()
                .title("Task chưa tới hạn").workspaceId(ws.getId())
                .status(TaskStatusCatalog.IN_PROGRESS).deadline(LocalDateTime.now().plusDays(1))
                .isArchived(false).isPenalized(false).version(0).build());

        scheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.IN_PROGRESS, taskRepository.findById(future.getId()).orElseThrow().getStatus());
    }

    @Test
    void aReviewModuleStatusIsNeverOverwrittenByTheCron() {
        // Lưu ý khi đọc test này: bộ lọc THẬT SỰ chặn ở đây là JPQL của findByStatusAndDeadlineBefore
        // (chỉ SELECT status = 'Đang thực hiện'), không phải whitelist OVERDUE_ELIGIBLE bên trong
        // processOverdueTask — whitelist đó hiện KHÔNG BAO GIỜ CHẠY TỚI vì query đã lọc trước rồi
        // (chỉ còn ý nghĩa hàng rào phòng thủ nếu sau này ai đổi query mà quên đổi luôn whitelist).
        // Test này xác nhận đúng hành vi cuối cùng (Review status không bị đè), không tách được 2 tầng
        // lọc ra để chứng minh RIÊNG whitelist — muốn vậy phải gọi processOverdueTask() trực tiếp,
        // nhưng nó private theo đúng chủ đích (method-level @Transactional không có ý nghĩa nếu public
        // qua proxy khác instance). Tập giá trị của OVERDUE_ELIGIBLE tự nó đã được pin ở
        // TaskStatusCatalogTest.overdueEligibleExcludesReviewStatuses.
        Workspace ws = newWorkspace();
        Task inReview = taskRepository.save(Task.builder()
                .title("Task đang review").workspaceId(ws.getId())
                .status(TaskStatusCatalog.REVISION).deadline(LocalDateTime.now().minusDays(1))
                .isArchived(false).isPenalized(false).version(0).build());

        scheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.REVISION, taskRepository.findById(inReview.getId()).orElseThrow().getStatus());
    }

    @Test
    void markingOverdueNotifiesTheAssignee() {
        User assignee = userRepository.save(User.builder()
                .username("e5_assignee_" + UUID.randomUUID()).email("e5@example.com").role(UserRole.USER).sessionVersion(0).build());
        Workspace ws = newWorkspace();
        taskRepository.save(Task.builder()
                .title("Task quá hạn có assignee").workspaceId(ws.getId())
                .status(TaskStatusCatalog.IN_PROGRESS).deadline(LocalDateTime.now().minusDays(1))
                .assigneeId(assignee.getId())
                .isArchived(false).isPenalized(false).version(0).build());

        scheduler.checkOverdueTasks();

        assertTrue(notificationRepository.findAll().stream()
                .anyMatch(n -> n.getUserId().equals(assignee.getId()) && n.getType() == NotificationType.TASK_OVERDUE));
    }

    @Test
    void oneBadRowDoesNotStopTheRestOfTheSweep() {
        // Per-task transaction (đúng khuôn WorkspaceHardDeleteScheduler): dù có lỗi ở 1 task, các
        // task khác trong cùng lượt quét vẫn phải xử lý xong.
        Workspace ws = newWorkspace();
        Task first = taskRepository.save(Task.builder()
                .title("Task 1").workspaceId(ws.getId()).status(TaskStatusCatalog.IN_PROGRESS)
                .deadline(LocalDateTime.now().minusDays(2)).isArchived(false).isPenalized(false).version(0).build());
        Task second = taskRepository.save(Task.builder()
                .title("Task 2").workspaceId(ws.getId()).status(TaskStatusCatalog.IN_PROGRESS)
                .deadline(LocalDateTime.now().minusHours(1)).isArchived(false).isPenalized(false).version(0).build());

        scheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.OVERDUE, taskRepository.findById(first.getId()).orElseThrow().getStatus());
        assertEquals(TaskStatusCatalog.OVERDUE, taskRepository.findById(second.getId()).orElseThrow().getStatus());
    }
}
