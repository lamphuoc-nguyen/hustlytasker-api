package xyz.hustlytasker.payroll;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * OC D8 (OPEN_ITEMS N22, OC-33), moved onto payroll periods in round A: the Lock writes its snapshot rows and ranks with
 * {@code save()} (pending, not flushed) and ends with {@code PayrollPeriodRepository.casLock}, a bulk JPQL UPDATE with
 * {@code clearAutomatically}. Without {@code flushAutomatically} the clear would silently drop whatever was still pending —
 * no exception, no log. The old D10 backfill on {@code PayrollLock} that this file used to pin is gone with PayrollLock.
 * Same shape for Close ({@code casClose}) after the relabel of unfinished tasks.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class PayrollLockBackfillFlushIntegrationTest {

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

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private UserRepository userRepository;

    @Test
    void pendingSnapshotRowsAndAManagedEdit_surviveTheClearOfCasLockAndCasClose() {
        Profile profile = profileRepository.save(Profile.builder().name("D8_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("D8WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("October 2026").build());
        User editor = userRepository.save(User.builder().username("d8_editor_" + UUID.randomUUID()).email("d8_editor@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        MonthlyRank rank = monthlyRankRepository.save(MonthlyRank.builder().userId(editor.getId()).workspaceId(ws.getId())
                .payrollPeriodId(period.getId()).totalTasks(0).build());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId())
                    .workspaceId(ws.getId()).kind(PayrollPeriodItemKind.TASK).taskId("task-" + UUID.randomUUID())
                    .assigneeId(editor.getId()).valueVnd(new BigDecimal("100")).build()); // pending INSERT
            MonthlyRank managed = monthlyRankRepository.findById(rank.getId()).orElseThrow();
            managed.setTotalTasks(1);
            managed.setBaseVnd(new BigDecimal("100"));
            monthlyRankRepository.save(managed); // pending UPDATE, as the Lock leaves them
            assertEquals(1, payrollPeriodRepository.casLock(period.getId(), LocalDateTime.now(), "admin", 0));
        });

        assertEquals(1, payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(ws.getId(), period.getId(),
                PayrollPeriodItemKind.TASK).size(), "the snapshot row saved before casLock must be written");
        MonthlyRank after = monthlyRankRepository.findById(rank.getId()).orElseThrow();
        assertEquals(1, after.getTotalTasks(), "an edit pending before casLock is not thrown away by its clear()");
        assertEquals(0, new BigDecimal("100").compareTo(after.getBaseVnd()));
        assertEquals(PayrollPeriodStatus.LOCKED, payrollPeriodRepository.findById(period.getId()).orElseThrow().getStatus());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            MonthlyRank managed = monthlyRankRepository.findById(rank.getId()).orElseThrow();
            managed.setTotalTasks(7); // round A2: was totalPenalty, no longer mapped — any managed column pins the rule
            monthlyRankRepository.save(managed);
            assertEquals(1, payrollPeriodRepository.casClose(period.getId(), LocalDateTime.now(), "admin", 1));
        });
        assertEquals(7, monthlyRankRepository.findById(rank.getId()).orElseThrow().getTotalTasks());
        assertEquals(PayrollPeriodStatus.CLOSED, payrollPeriodRepository.findById(period.getId()).orElseThrow().getStatus());
    }
}
