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
import xyz.hustlytasker.payroll.entity.BonusTier;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.BonusTierRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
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
 * F13 Giai đoạn D, moved onto payroll periods in round A (plan §5 M2 "two tabs Lock at once"): N simultaneous
 * {@code POST /api/v1/workspaces/{ws}/payroll/periods/{id}/bonus} on ONE period produce exactly one winner (200); every other
 * call waits on the period's advisory lock, then reads LOCKED and gets 1197 — a 400, never a 500 — and the period holds ONE
 * snapshot: one item per task, one rank and one bonus per editor.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollBonusCalculationRaceIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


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
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;
    @Autowired private BonusTierRepository bonusTierRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    @Test
    void exactlyOneOfManySimultaneousLocksOfAPeriodSucceeds_theOthersGet1197_oneSnapshot() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("RaRaceProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("RaRace_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("October 2026").build());
        bonusTierRepository.save(BonusTier.builder().profileId(profile.getId()).rank(1).percent(BigDecimal.TEN).build());

        List<User> editors = IntStream.range(0, 3).mapToObj(i -> userRepository.save(User.builder()
                .username("ra_race_editor_" + i + "_" + UUID.randomUUID()).email("ra_race_e" + i + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build())).toList();
        for (int i = 0; i < 6; i++) {
            User editor = editors.get(i % editors.size());
            taskRepository.save(Task.builder().title("RA race task " + i).workspaceId(ws.getId()).profileId(profile.getId())
                    .payrollPeriodId(period.getId()).assigneeId(editor.getId()).status(TaskStatusCatalog.COMPLETED)
                    .value(BigDecimal.valueOf(100L * (i + 1))).isArchived(false).version(0).build());
        }

        int concurrency = 5;
        List<String> bearers = IntStream.range(0, concurrency).mapToObj(i -> {
            User admin = userRepository.save(User.builder()
                    .username("ra_race_admin_" + i + "_" + UUID.randomUUID()).email("ra_race_admin" + i + "@example.com")
                    .role(UserRole.USER).sessionVersion(0).build());
            xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
            profileAccessRepository.save(ProfileAccess.builder()
                    .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
            return bearerFor(admin);
        }).collect(Collectors.toList());

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch startingGate = new CountDownLatch(1);
        List<Integer> statuses;
        List<String> bodies;
        try {
            List<Future<MvcResult>> futures = bearers.stream()
                    .map(bearer -> pool.submit(() -> {
                        startingGate.await();
                        return mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/payroll/periods/" + period.getId()
                                        + "/bonus").with(csrf()).header("Authorization", bearer))
                                .andReturn();
                    }))
                    .collect(Collectors.toList());
            startingGate.countDown();
            List<MvcResult> results = futures.stream().map(f -> {
                try {
                    return f.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).toList();
            statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
            bodies = results.stream().map(r -> {
                try {
                    return r.getResponse().getContentAsString();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).toList();
        } finally {
            pool.shutdown();
        }

        assertEquals(1, statuses.stream().filter(s -> s == 200).count(),
                "exactly one Lock wins although " + concurrency + " admins clicked at once: " + statuses + " " + bodies);
        long lostWith1197 = bodies.stream().filter(b -> b.contains("\"code\":1197")).count();
        assertEquals(concurrency - 1, lostWith1197, "every other call reads LOCKED after the lock and gets 1197: " + bodies);
        assertTrue(statuses.stream().noneMatch(s -> s >= 500), "no 500: " + statuses);

        assertEquals(PayrollPeriodStatus.LOCKED, payrollPeriodRepository.findById(period.getId()).orElseThrow().getStatus());
        assertEquals(6, payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(ws.getId(), period.getId(),
                PayrollPeriodItemKind.TASK).size(), "one item per task, no duplicate snapshot");
        assertEquals(3, monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(ws.getId(), period.getId()).size());
        assertEquals(1, monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(ws.getId(), period.getId()).size());
    }
}
