package xyz.hustlytasker.payroll;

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
import xyz.hustlytasker.payroll.entity.BonusConfig;
import xyz.hustlytasker.payroll.entity.BonusTier;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.BonusConfigRepository;
import xyz.hustlytasker.payroll.repository.BonusTierRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Payroll period round A — what used to pin the PayrollLock write order (D10 backfill) now pins its retirement: the period's
 * state lives in {@code PayrollPeriod.status} only. A legacy {@code PayrollLock} row saying "locked" for the same month does
 * not stop the Lock of an OPEN period, and nothing writes {@code PayrollLock} or reads {@code BonusConfig} any more (the
 * bonus comes from {@code BonusTier}). Lock → Unlock → Lock re-creates exactly one rank and one bonus per editor, keyed by
 * the period, carrying the legacy month of a legacy period.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class PayrollLockOrderingIntegrationTest {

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

    @Autowired private PayrollBonusService payrollBonusService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollLockRepository payrollLockRepository;
    @Autowired private BonusConfigRepository bonusConfigRepository;
    @Autowired private BonusTierRepository bonusTierRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;

    @Test
    void legacyPayrollLockAndBonusConfigAreIgnored_relockReplacesRanksAndBonusesOfThePeriod() {
        Profile profile = profileRepository.save(Profile.builder().name("RaOrder_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("RaOrder_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
        User admin = userRepository.save(User.builder().username("ra_order_admin_" + UUID.randomUUID())
                .email("ra_order_admin@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId())
                .role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        User e1 = userRepository.save(User.builder().username("ra_order_e1_" + UUID.randomUUID()).email("ra_e1@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        User e2 = userRepository.save(User.builder().username("ra_order_e2_" + UUID.randomUUID()).email("ra_e2@example.com")
                .role(UserRole.USER).sessionVersion(0).build());

        // A legacy period (as V80 made them) and the old cycle state that USED to decide everything.
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("September 2026").legacyMonth(9).legacyYear(2026).build());
        payrollLockRepository.save(PayrollLock.builder().month(9).year(2026).workspaceId(ws.getId()).profileId(profile.getId())
                .isLocked(true).lockedBy(admin.getId()).lockedAt(LocalDateTime.now()).build());
        bonusConfigRepository.save(BonusConfig.builder().profileId(profile.getId()).top1Enabled(true)
                .top1Percent(new BigDecimal("50")).build());
        bonusTierRepository.save(BonusTier.builder().profileId(profile.getId()).rank(1).percent(BigDecimal.TEN).build());

        taskRepository.save(Task.builder().title("t1").workspaceId(ws.getId()).profileId(profile.getId())
                .payrollPeriodId(period.getId()).assigneeId(e1.getId()).status(TaskStatusCatalog.COMPLETED)
                .value(BigDecimal.valueOf(1000)).isArchived(false).isPenalized(false).version(0).build());
        taskRepository.save(Task.builder().title("t2").workspaceId(ws.getId()).profileId(profile.getId())
                .payrollPeriodId(period.getId()).assigneeId(e2.getId()).status(TaskStatusCatalog.COMPLETED)
                .value(BigDecimal.valueOf(500)).isArchived(false).isPenalized(false).version(0).build());
        long payrollLocksBefore = payrollLockRepository.count();

        payrollBonusService.lock(admin.getId(), ws.getId(), period.getId());
        assertRanksAndBonus(ws, period, e1);

        payrollBonusService.unlock(admin.getId(), ws.getId(), period.getId());
        assertTrue(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(ws.getId(), period.getId()).isEmpty());
        assertTrue(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(ws.getId(), period.getId()).isEmpty());
        assertEquals(PayrollPeriodStatus.OPEN, payrollPeriodRepository.findById(period.getId()).orElseThrow().getStatus());

        payrollBonusService.lock(admin.getId(), ws.getId(), period.getId());
        assertRanksAndBonus(ws, period, e1);

        assertEquals(payrollLocksBefore, payrollLockRepository.count(), "PayrollLock is neither written nor deleted any more");
    }

    private void assertRanksAndBonus(Workspace ws, PayrollPeriod period, User top) {
        List<MonthlyRank> ranks = monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(ws.getId(), period.getId());
        assertEquals(2, ranks.size());
        for (MonthlyRank rank : ranks) {
            assertEquals(period.getId(), rank.getPayrollPeriodId());
            assertEquals(9, rank.getMonth(), "a legacy period's rows keep its month");
            assertEquals(2026, rank.getYear());
            assertNull(rank.getPayrollLockId(), "PayrollLock retired: no rank points at one");
        }
        List<MonthlyBonus> bonuses = monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(ws.getId(),
                period.getId());
        assertEquals(1, bonuses.size());
        assertEquals(top.getId(), bonuses.get(0).getUserId());
        assertEquals(0, new BigDecimal("100").compareTo(bonuses.get(0).getBonusAmount()),
                "10% from BonusTier, not the 50% of the old BonusConfig");
    }
}
