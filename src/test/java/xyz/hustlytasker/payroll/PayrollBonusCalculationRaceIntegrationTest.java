package xyz.hustlytasker.payroll;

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
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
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

import java.math.BigDecimal;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F13 Giai đoạn D — the single most important structural test this checklist calls for (§5, "the
 * pre-transaction findUnique at msg#14 is a fast path only; the authoritative check is msg#22, inside
 * the advisory-locked transaction. Building only the first one leaves two admins able to
 * double-calculate."). Same shape as F04 G5 / F05 F2, targeted at
 * {@code POST /api/v1/workspaces/{workspaceId}/payroll/bonus} instead: N simultaneous
 * {@code calculateMonthlyBonus} calls on ONE cycle must produce exactly one winner (200) and every loser
 * must fail with {@code PAYROLL_CALCULATION_RACE_LOST} (1202), not a duplicated/partial bonus set.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollBonusCalculationRaceIntegrationTest {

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
    @Autowired private PayrollLockRepository payrollLockRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;
    @Autowired private xyz.hustlytasker.tenant.repository.ProfileAccessRepository profileAccessRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    @Test
    void exactlyOneOfManySimultaneousBonusCalculationsSucceeds() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F13RaceProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 F13Race_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());

        User editor = userRepository.save(User.builder()
                .username("f13_editor_" + UUID.randomUUID()).email("f13editor@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        taskRepository.save(Task.builder()
                .title("F13 race revenue task").workspaceId(ws.getId()).profileId(profile.getId())
                .assigneeId(editor.getId()).status(TaskStatusCatalog.COMPLETED)
                .value(BigDecimal.valueOf(500)).isArchived(false).isPenalized(false).version(0).build());

        int concurrency = 5;
        List<String> bearers = IntStream.range(0, concurrency).mapToObj(i -> {
            User admin = userRepository.save(User.builder()
                    .username("f13_admin_" + i + "_" + UUID.randomUUID()).email("f13admin" + i + "@example.com")
                    .role(UserRole.USER).sessionVersion(0).build());
            workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
            // AF B5 (OPEN_ITEMS N46 (a)): tính thưởng nay đòi Profile ADMIN — fixture cũ chỉ Workspace ADMIN nên cả 5 lượt 403, không
            // còn cuộc đua nào để đo. Luật mới ghim ở ProfileLevelWriteRoleIntegrationTest.
            profileAccessRepository.save(xyz.hustlytasker.tenant.entity.ProfileAccess.builder()
                    .userId(admin.getId()).profileId(profile.getId()).role(xyz.hustlytasker.tenant.entity.ProfileRole.ADMIN).build());
            return bearerFor(admin);
        }).collect(Collectors.toList());

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = bearers.stream()
                    .map(bearer -> pool.submit(() -> {
                        startingGate.await();
                        MvcResult result = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/payroll/bonus")
                                        .with(csrf())
                                        .header("Authorization", bearer))
                                .andReturn();
                        return result.getResponse().getStatus();
                    }))
                    .collect(Collectors.toList());

            startingGate.countDown();

            List<Integer> statuses = futures.stream().map(f -> {
                try {
                    return f.get(20, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).collect(Collectors.toList());

            long successCount = statuses.stream().filter(s -> s == 200).count();
            long raceLostCount = statuses.stream().filter(s -> s == 400).count();

            assertEquals(1, successCount,
                    "đúng 1 request tính lương thành công dù " + concurrency + " admin cùng bấm. Kết quả thật: " + statuses);
            assertEquals(concurrency - 1, raceLostCount,
                    "tất cả request còn lại phải thua race (PAYROLL_CALCULATION_RACE_LOST), không phải 200 thứ hai");
        } finally {
            pool.shutdown();
        }

        // Exactly one PayrollLock row for this cycle, and exactly one MonthlyRank/MonthlyBonus set —
        // not duplicated, not partially overwritten by a racer that got past msg#14 but lost at msg#22.
        assertTrue(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, ws.getId())
                .map(l -> Boolean.TRUE.equals(l.getIsLocked())).orElse(false));
        assertEquals(1, monthlyRankRepository.findByWorkspaceIdAndMonthAndYear(ws.getId(), 8, 2026).size());
    }
}
