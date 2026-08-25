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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F05 F2 — test đua thật, quan trọng nhất của cả feature: N editor cùng claim 1 task trên phiên chợ,
 * đúng 1 người thắng. Cùng khuôn {@code TaskConcurrentStatusUpdateIntegrationTest} (F04 G5) nhưng
 * khác ở chỗ mỗi request dùng 1 user riêng (claim gắn caller làm assignee, không phải request body
 * chọn assignee), và version KHÔNG đổi giữa các request — CAS 4 điều kiện (A2) phải tự phân definitive
 * winner qua {@code assigneeId IS NULL}, không chỉ qua version.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskMarketplaceClaimRaceIntegrationTest {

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
    void exactlyOneOfManySimultaneousClaimsSucceeds() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F2Profile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F2Workspace_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Task task = taskRepository.save(Task.builder()
                .title("F2 race target").workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0).build());

        int concurrency = 5;
        List<String> bearers = IntStream.range(0, concurrency).mapToObj(i -> {
            User editor = userRepository.save(User.builder()
                    .username("f2_editor_" + i + "_" + UUID.randomUUID()).email("f2_" + i + "@example.com")
                    .role(UserRole.USER).sessionVersion(0).build());
            workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
            return bearerFor(editor);
        }).collect(Collectors.toList());

        String body = "{\"version\":0}";

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = bearers.stream()
                    .map(bearer -> pool.submit(() -> {
                        startingGate.await();
                        MvcResult result = mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim")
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

            assertEquals(1, successCount, "đúng 1 editor claim thành công dù " + concurrency + " request cùng gửi. Kết quả thật: " + statuses);
            assertEquals(concurrency - 1, conflictCount, "tất cả request còn lại phải nhận 409 TASK_ALREADY_CLAIMED");
        } finally {
            pool.shutdown();
        }

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.ASSIGNED, reloaded.getStatus());
        assertEquals(1, reloaded.getVersion(), "version chỉ tăng đúng 1 lần bất kể bao nhiêu request cùng tranh chấp");
    }
}
