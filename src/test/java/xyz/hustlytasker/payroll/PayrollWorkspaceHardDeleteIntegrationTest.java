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
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F13 Giai đoạn D — closes the F02 debt {@code PayrollWorkspaceEventListener} exists for (the cron used to swallow a
 * RESTRICT violation for every workspace carrying payroll rows, every night). Payroll period round A (plan §4.4) adds the
 * other half: a workspace that has PAID someone keeps its payroll history — the cron asks {@code WorkspaceHardDeleteGuard}
 * first and skips it, so NOTHING of it is cleaned (no task, no period, no payroll row); without PAID history the whole period
 * tree goes (items incl. an adjustment pointing at another item, payroll rows, bonuses, ranks, legacy locks, the tasks' period
 * labels, periods) and the workspace is deleted.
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
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private TaskRepository taskRepository;

    @Test
    void legacyRowsWithoutPaidHistory_areCleared_andTheWorkspaceIsDeleted() {
        Workspace expired = expiredWorkspace("F13HardDelete");
        User editor = editor("f13_harddelete_editor");

        Payroll unpaid = payrollRepository.save(Payroll.builder()
                .userId(editor.getId()).month(6).year(2026).workspaceId(expired.getId())
                .baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(Payroll.STATUS_UNPAID).build());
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
        assertTrue(payrollRepository.findById(unpaid.getId()).isEmpty());
        assertTrue(monthlyBonusRepository.findById(bonus.getId()).isEmpty());
        assertTrue(payrollLockRepository.findById(lock.getId()).isEmpty());
    }

    /**
     * Periods reference the workspace with RESTRICT and are referenced (RESTRICT) by tasks, payroll rows, bonuses, ranks and
     * snapshot items — including an adjustment pointing at another item. Without a PAID row the listener clears all of them
     * in order (a REVERTED row is history of a payment undone, not paid history), so the hard delete goes through.
     */
    @Test
    void periodTreeWithoutPaidHistory_isCleared_andTheWorkspaceIsDeleted() {
        Workspace expired = expiredWorkspace("RA_HardDelete");
        User editor = editor("ra_harddelete_editor");
        Tree tree = periodTree(expired, editor, Payroll.STATUS_REVERTED);

        int deletedCount = workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(deletedCount >= 1);
        assertTrue(workspaceRepository.findById(expired.getId()).isEmpty(), "the period tree must not block the hard delete");
        assertTrue(payrollPeriodRepository.findById(tree.locked.getId()).isEmpty());
        assertTrue(payrollPeriodRepository.findById(tree.open.getId()).isEmpty());
        assertTrue(payrollPeriodItemRepository.findById(tree.item.getId()).isEmpty());
        assertTrue(payrollPeriodItemRepository.findById(tree.adjustment.getId()).isEmpty());
        assertTrue(payrollRepository.findById(tree.payroll.getId()).isEmpty());
        assertTrue(monthlyBonusRepository.findById(tree.bonus.getId()).isEmpty());
        assertTrue(monthlyRankRepository.findById(tree.rank.getId()).isEmpty());
        assertTrue(taskRepository.findById(tree.task.getId()).isEmpty());
    }

    /** Plan §4.4: a PAID row keeps the workspace — refused before the cleanup event, so not even its tasks are touched. */
    @Test
    void periodTreeWithAPaidRow_isKept_nothingIsCleaned() {
        Workspace expired = expiredWorkspace("RA_HardDeletePaid");
        User editor = editor("ra_harddelete_paid_editor");
        Tree tree = periodTree(expired, editor, Payroll.STATUS_PAID);

        workspaceService.hardDeleteExpiredWorkspaces();

        Workspace kept = workspaceRepository.findById(expired.getId()).orElseThrow(() ->
                new AssertionError("a workspace with PAID payroll must not be hard-deleted"));
        assertEquals(WorkspaceStatus.SOFT_DELETED, kept.getStatus());
        assertEquals(PayrollPeriodStatus.LOCKED, payrollPeriodRepository.findById(tree.locked.getId()).orElseThrow().getStatus());
        assertTrue(payrollPeriodRepository.findById(tree.open.getId()).isPresent());
        assertTrue(payrollPeriodItemRepository.findById(tree.item.getId()).isPresent());
        assertTrue(payrollPeriodItemRepository.findById(tree.adjustment.getId()).isPresent());
        assertEquals(Payroll.STATUS_PAID, payrollRepository.findById(tree.payroll.getId()).orElseThrow().getStatus());
        assertTrue(monthlyBonusRepository.findById(tree.bonus.getId()).isPresent());
        assertTrue(monthlyRankRepository.findById(tree.rank.getId()).isPresent());
        Task task = taskRepository.findById(tree.task.getId()).orElseThrow(() ->
                new AssertionError("the guard runs before the task listener: tasks are kept too"));
        assertEquals(tree.locked.getId(), task.getPayrollPeriodId());

        // A legacy PAID row without a period keeps the workspace as well.
        Workspace legacy = expiredWorkspace("RA_HardDeleteLegacyPaid");
        payrollRepository.save(Payroll.builder().userId(editor.getId()).month(5).year(2026).workspaceId(legacy.getId())
                .baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(Payroll.STATUS_PAID).paidAt(LocalDateTime.now()).build());
        workspaceService.hardDeleteExpiredWorkspaces();
        assertTrue(workspaceRepository.findById(legacy.getId()).isPresent());
    }

    // ---------------------------------------------------------------------------------------------------------------

    private record Tree(PayrollPeriod locked, PayrollPeriod open, Task task, PayrollPeriodItem item,
                        PayrollPeriodItem adjustment, Payroll payroll, MonthlyBonus bonus, MonthlyRank rank) {
    }

    private Tree periodTree(Workspace ws, User editor, String payrollStatus) {
        LocalDateTime now = LocalDateTime.now();
        PayrollPeriod locked = payrollPeriodRepository.save(PayrollPeriod.builder()
                .workspaceId(ws.getId()).profileId(ws.getProfileId()).name("September 2026")
                .status(PayrollPeriodStatus.LOCKED).lockedAt(now).build());
        PayrollPeriod open = payrollPeriodRepository.save(PayrollPeriod.builder()
                .workspaceId(ws.getId()).profileId(ws.getProfileId()).name("October 2026").build());
        Task task = taskRepository.save(Task.builder().title("RA hard delete")
                .workspaceId(ws.getId()).profileId(ws.getProfileId()).payrollPeriodId(locked.getId())
                .assigneeId(editor.getId()).status(TaskStatusCatalog.COMPLETED)
                .isArchived(false).isPenalized(false).version(0).build());
        PayrollPeriodItem item = payrollPeriodItemRepository.save(PayrollPeriodItem.builder()
                .payrollPeriodId(locked.getId()).workspaceId(ws.getId()).kind(PayrollPeriodItemKind.TASK).taskId(task.getId())
                .assigneeId(editor.getId()).valueVnd(BigDecimal.TEN).build());
        PayrollPeriodItem adjustment = payrollPeriodItemRepository.save(PayrollPeriodItem.builder()
                .payrollPeriodId(open.getId()).workspaceId(ws.getId()).kind(PayrollPeriodItemKind.ADJUSTMENT)
                .sourceItemId(item.getId()).assigneeId(editor.getId()).valueVnd(BigDecimal.ONE)
                .reason("value changed after lock").build());
        Payroll payroll = payrollRepository.save(Payroll.builder()
                .userId(editor.getId()).payrollPeriodId(locked.getId()).workspaceId(ws.getId())
                .baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(payrollStatus).paidAt(now)
                .revertedAt(Payroll.STATUS_REVERTED.equals(payrollStatus) ? now : null)
                .revertReason(Payroll.STATUS_REVERTED.equals(payrollStatus) ? "paid twice" : null)
                .build());
        MonthlyBonus bonus = monthlyBonusRepository.save(MonthlyBonus.builder()
                .userId(editor.getId()).payrollPeriodId(locked.getId()).rank(1).revenue(BigDecimal.TEN)
                .executionTimeHours(0d).bonusAmount(BigDecimal.ONE).calculatedAt(now).workspaceId(ws.getId()).build());
        MonthlyRank rank = monthlyRankRepository.save(MonthlyRank.builder()
                .userId(editor.getId()).payrollPeriodId(locked.getId()).workspaceId(ws.getId()).build());
        return new Tree(locked, open, task, item, adjustment, payroll, bonus, rank);
    }

    private Workspace expiredWorkspace(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(tag + "Expired_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(31))
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .cycleMonth(6).cycleYear(2026)
                .build());
    }

    private User editor(String tag) {
        return userRepository.save(User.builder()
                .username(tag + "_" + UUID.randomUUID()).email(tag + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }
}
