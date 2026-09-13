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
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.repository.BonusConfigRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * F13 Giai đoạn D — D10's exact create-order (checklist §1 D10 Chốt), verified against a real Postgres
 * instead of Mockito's {@code InOrder} (see {@code PayrollBonusServiceImplTest} for the mock-level
 * ordering proof). Two things a "ranks exist" test would miss: (1) every {@code MonthlyRank} row of a
 * just-calculated cycle actually carries a non-null {@code payrollLockId} pointing at THAT cycle's lock
 * — proving the D10 backfill {@code UPDATE} really ran, not just that {@code createMany} succeeded with
 * option (a)'s null-forever shape; (2) a SECOND calculation on the SAME cycle (after reverting the first)
 * re-backfills correctly against the NEW lock's id, not the old one.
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
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private BonusConfigRepository bonusConfigRepository;
    @Autowired private PayrollLockRepository payrollLockRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;
    @Autowired private xyz.hustlytasker.tenant.repository.ProfileAccessRepository profileAccessRepository;

    @Test
    void calculate_everyMonthlyRankRowBackfillsThisCyclesLockId_andRecalculationRepointsToNewLock() {
        Profile profile = profileRepository.save(Profile.builder().name("F13OrderProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 F13Order_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());
        User admin = userRepository.save(User.builder()
                .username("f13_order_admin_" + UUID.randomUUID()).email("f13order@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        // AF B5 (OPEN_ITEMS N46 (a)): tính thưởng nay đòi Profile ADMIN — fixture cũ chỉ cấp Workspace ADMIN (luật cũ). Luật mới ghim
        // ở ProfileLevelWriteRoleIntegrationTest.
        profileAccessRepository.save(xyz.hustlytasker.tenant.entity.ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(xyz.hustlytasker.tenant.entity.ProfileRole.ADMIN).build());

        User editor1 = userRepository.save(User.builder()
                .username("f13_order_e1_" + UUID.randomUUID()).email("f13e1@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        User editor2 = userRepository.save(User.builder()
                .username("f13_order_e2_" + UUID.randomUUID()).email("f13e2@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        taskRepository.save(Task.builder().title("t1").workspaceId(ws.getId()).profileId(profile.getId())
                .assigneeId(editor1.getId()).status(TaskStatusCatalog.COMPLETED)
                .value(BigDecimal.valueOf(1000)).isArchived(false).isPenalized(false).version(0).build());
        taskRepository.save(Task.builder().title("t2").workspaceId(ws.getId()).profileId(profile.getId())
                .assigneeId(editor2.getId()).status(TaskStatusCatalog.COMPLETED)
                .value(BigDecimal.valueOf(500)).isArchived(false).isPenalized(false).version(0).build());
        bonusConfigRepository.save(BonusConfig.builder().profileId(profile.getId())
                .top1Enabled(true).top1Percent(BigDecimal.TEN).build());

        payrollBonusService.calculate(admin.getId(), ws.getId());

        PayrollLock lock1 = payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, ws.getId()).orElseThrow();
        List<MonthlyRank> ranks1 = monthlyRankRepository.findByWorkspaceIdAndMonthAndYear(ws.getId(), 8, 2026);
        assertEquals(2, ranks1.size());
        for (MonthlyRank r : ranks1) {
            assertEquals(lock1.getId(), r.getPayrollLockId(),
                    "D10 backfill must point every rank row at THIS cycle's lock, not stay null");
        }

        // Revert (unlocks) then recalculate — the SECOND calculation creates a NEW PayrollLock row
        // (upsert finds none since revert deleted it), and the backfill must repoint at the NEW id.
        payrollBonusService.revert(admin.getId(), ws.getId());
        assertTrue(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, ws.getId()).isEmpty());

        payrollBonusService.calculate(admin.getId(), ws.getId());
        PayrollLock lock2 = payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, ws.getId()).orElseThrow();
        List<MonthlyRank> ranks2 = monthlyRankRepository.findByWorkspaceIdAndMonthAndYear(ws.getId(), 8, 2026);
        assertEquals(2, ranks2.size());
        for (MonthlyRank r : ranks2) {
            assertEquals(lock2.getId(), r.getPayrollLockId(),
                    "recalculation must backfill against the NEW lock's id, not a stale one");
        }
    }
}
