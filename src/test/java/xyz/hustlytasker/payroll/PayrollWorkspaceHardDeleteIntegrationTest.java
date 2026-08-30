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
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F13 Giai đoạn D — closes the F02 debt {@code PayrollWorkspaceEventListener} exists for (§0/§5 of the
 * checklist): before that listener, {@code hardDeleteExpiredWorkspaces} silently swallowed a
 * {@code DataIntegrityViolationException} for every workspace still carrying {@code Payroll}/
 * {@code MonthlyBonus}/{@code PayrollLock} rows (all three FK {@code ON DELETE RESTRICT}) and logged it
 * every night at 03:00, forever. This proves the cron now actually succeeds once the listener has run.
 * Same fixture shape as {@code WorkspaceHardDeleteIntegrationTest} (F02/F03), extended with the three
 * F13 tables.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class PayrollWorkspaceHardDeleteIntegrationTest {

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
    @Autowired private PayrollRepository payrollRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;
    @Autowired private PayrollLockRepository payrollLockRepository;

    @Test
    void hardDeleteExpiredWorkspaces_carryingPayrollRows_nowSucceedsInsteadOfSwallowingRestrictError() {
        Profile profile = profileRepository.save(Profile.builder().name("F13HardDeleteProfile_" + UUID.randomUUID()).build());
        Workspace expired = workspaceRepository.save(Workspace.builder()
                .name("F13HardDeleteExpired_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(31))
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .cycleMonth(6).cycleYear(2026)
                .build());
        User editor = userRepository.save(User.builder()
                .username("f13_harddelete_editor_" + UUID.randomUUID()).email("f13harddelete@example.com")
                .role(UserRole.USER).sessionVersion(0).build());

        Payroll payroll = payrollRepository.save(Payroll.builder()
                .userId(editor.getId()).month(6).year(2026).workspaceId(expired.getId())
                .baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(Payroll.STATUS_PAID).build());
        MonthlyBonus bonus = monthlyBonusRepository.save(MonthlyBonus.builder()
                .userId(editor.getId()).month(6).year(2026).rank(1).revenue(BigDecimal.valueOf(1000))
                .executionTimeHours(0d).bonusAmount(BigDecimal.TEN).calculatedAt(LocalDateTime.now())
                .workspaceId(expired.getId()).build());
        PayrollLock lock = payrollLockRepository.save(PayrollLock.builder()
                .month(6).year(2026).isLocked(true).lockedAt(LocalDateTime.now()).lockedBy(editor.getId())
                .workspaceId(expired.getId()).build());

        int deletedCount = workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(deletedCount >= 1);
        assertTrue(workspaceRepository.findById(expired.getId()).isEmpty(),
                "workspace must actually be hard-deleted, not silently skipped by the RESTRICT FK");
        assertTrue(payrollRepository.findById(payroll.getId()).isEmpty());
        assertTrue(monthlyBonusRepository.findById(bonus.getId()).isEmpty());
        assertTrue(payrollLockRepository.findById(lock.getId()).isEmpty());
    }
}
