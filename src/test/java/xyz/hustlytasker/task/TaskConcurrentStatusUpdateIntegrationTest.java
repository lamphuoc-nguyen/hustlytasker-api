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
import org.springframework.test.web.servlet.MvcResult;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

/**
 * G5 — 2 request đổi status cùng lúc trên CÙNG 1 task, cùng {@code version} đọc được, phải đúng 1
 * thành công và cái còn lại nhận {@code TASK_VERSION_CONFLICT}. Trước bộ test này, cả `A4` (CAS) lẫn
 * `TASK_VERSION_CONFLICT` chỉ được xác nhận bằng Mockito (mock trả về 0 row) — không có gì chứng
 * minh {@code UPDATE ... WHERE id=? AND version=?} thật sự khoá đúng trên Postgres thật dưới tải
 * đồng thời thay vì chỉ đúng về mặt lý thuyết.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskConcurrentStatusUpdateIntegrationTest {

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

    @Test
    void exactlyOneOfTwoSimultaneousStatusChangesSucceeds() throws Exception {
        User admin = userRepository.save(User.builder()
                .username("g5_admin_" + UUID.randomUUID()).email("g5@example.com").role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("G5Profile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("G5Workspace_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        // Spec v2 R4 (W1-B): "Nhận task" has an editor — an unassigned task can no longer be moved to a working status.
        Task task = taskRepository.save(Task.builder()
                .title("G5 task").workspaceId(ws.getId()).status(TaskStatusCatalog.ASSIGNED).assigneeId(admin.getId())
                .isArchived(false).isPenalized(false).version(0).build());

        String body = "{\"status\":\"" + TaskStatusCatalog.IN_PROGRESS + "\",\"version\":0}";
        String bearer = bearerFor(admin);
        int concurrency = 5;

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = IntStream.range(0, concurrency)
                    .mapToObj(i -> pool.submit(() -> {
                        startingGate.await();
                        MvcResult result = mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status")
                                        .with(csrf())
                                        .header("Authorization", bearer)
                                        .contentType("application/json")
                                        .content(body))
                                .andReturn();
                        return result.getResponse().getStatus();
                    }))
                    .collect(Collectors.toList());

            startingGate.countDown();

            List<Integer> statuses = futures.stream().map(f -> {
                try {
                    return f.get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).collect(Collectors.toList());

            long successCount = statuses.stream().filter(s -> s == 200).count();
            long conflictCount = statuses.stream().filter(s -> s == 409).count();

            assertEquals(1, successCount, "đúng 1 request được ghi, dù " + concurrency + " request cùng gửi cùng version. Kết quả thật: " + statuses);
            assertEquals(concurrency - 1, conflictCount, "tất cả request còn lại phải nhận 409 TASK_VERSION_CONFLICT, không phải 200 thứ hai hay lỗi khác");
        } finally {
            pool.shutdown();
        }

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reloaded.getStatus());
        assertEquals(1, reloaded.getVersion(), "version chỉ được tăng đúng 1 lần bất kể bao nhiêu request cùng tranh chấp");
    }

    // OC D5 (OPEN_ITEMS N58): mọi lần sửa task là JPQL CAS (luật A4) — câu UPDATE hàng loạt không qua
    // AuditingEntityListener nên `updatedAt` đứng yên sau lúc tạo. V51 đặt trigger BEFORE UPDATE trên "Task"
    // (cùng khuôn V48: trigger phủ MỌI đường, không tin từng câu nhớ set).
    //
    // So sánh HAI mốc đều do DB đóng (hai lượt CAS), không so với mốc lúc insert: mốc insert là đồng hồ JVM còn trigger
    // là đồng hồ Postgres — trên Docker Desktop hai đồng hồ lệch nhau hàng giây (đo 2026-09-22: DB chậm ~6 s), nên so
    // chéo hai nguồn là đo độ trôi đồng hồ chứ không đo trigger. Đọc từ DB ở cả hai đầu (timestamp(3)).
    @Test
    void casUpdateStatusMovesUpdatedAtForward() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("D5Profile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("D5Workspace_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        Task task = taskRepository.save(Task.builder()
                .title("D5 task").workspaceId(ws.getId()).status(TaskStatusCatalog.ASSIGNED)
                .isArchived(false).isPenalized(false).version(0).build());

        assertEquals(1, taskRepository.casUpdateStatus(task.getId(), TaskStatusCatalog.IN_PROGRESS, null, false, null, 0));
        java.time.LocalDateTime afterFirst = taskRepository.findById(task.getId()).orElseThrow().getUpdatedAt();
        Thread.sleep(20); // timestamp(3): chắc chắn qua một mili-giây

        assertEquals(1, taskRepository.casUpdateStatus(task.getId(), TaskStatusCatalog.ASSIGNED, null, false, null, 1));
        Task after = taskRepository.findById(task.getId()).orElseThrow();

        assertEquals(TaskStatusCatalog.ASSIGNED, after.getStatus());
        assertTrue(after.getUpdatedAt().isAfter(afterFirst),
                "updatedAt phải tiến sau mỗi CAS — lượt 1: " + afterFirst + ", lượt 2: " + after.getUpdatedAt()
                        + " (trước V51 cả hai đứng yên ở mốc insert)");
    }
}
