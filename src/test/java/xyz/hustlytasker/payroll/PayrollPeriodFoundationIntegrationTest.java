package xyz.hustlytasker.payroll;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.payroll.entity.BonusTier;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.BonusTierRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollCloseRule;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.MonthlyRankQuery;
import xyz.hustlytasker.task.rank.PayrollCycleGateQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Payroll period round A — the foundation the build agents code against, on a real Postgres migrated to V83: the
 * {@code payrollPeriodId} column of {@code Task} (written only by INSERT and the JPQL updates), the period CAS transitions, the
 * DB guards (name, PAID, one TASK item per task), the period aggregates, and the three {@code task.rank} adapters wired as beans.
 */
@SpringBootTest
@Testcontainers
class PayrollPeriodFoundationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired UserRepository userRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired PayrollRepository payrollRepository;
    @Autowired MonthlyRankRepository monthlyRankRepository;
    @Autowired BonusTierRepository bonusTierRepository;
    @Autowired PayrollPeriodQuery payrollPeriodQuery;
    @Autowired PayrollCycleGateQuery payrollCycleGateQuery;
    @Autowired MonthlyRankQuery monthlyRankQuery;
    @Autowired TransactionTemplate transactionTemplate;

    @Test
    void taskPeriod_isWrittenByInsertAndCasOnly_aStaleWholeEntitySaveCannotMoveItBack() {
        Workspace ws = workspace("ra_task_period");
        PayrollPeriod september = period(ws, "September 2026", PayrollPeriodStatus.OPEN);
        PayrollPeriod october = period(ws, "October 2026", PayrollPeriodStatus.OPEN);
        Task task = taskRepository.save(task(ws, september, null, TaskStatusCatalog.IN_PROGRESS, "100"));
        assertEquals(september.getId(), reload(task).getPayrollPeriodId(), "INSERT writes it");

        Task stale = reload(task);
        assertEquals(1, taskRepository.casSetPayrollPeriod(task.getId(), october.getId(), 0));
        Task moved = reload(task);
        assertEquals(october.getId(), moved.getPayrollPeriodId());
        assertEquals(1, moved.getVersion());
        assertEquals(0, taskRepository.casSetPayrollPeriod(task.getId(), september.getId(), 0), "stale version: no write");

        // A whole-entity save of a copy read before the move (another code path) leaves the period alone.
        stale.setTitle("edited elsewhere");
        stale.setPayrollPeriodId(september.getId());
        taskRepository.save(stale);
        Task after = reload(task);
        assertEquals("edited elsewhere", after.getTitle());
        assertEquals(october.getId(), after.getPayrollPeriodId(), "updatable=false: the stale period is not written back");

        assertTrue(taskRepository.existsByWorkspaceIdAndPayrollPeriodId(ws.getId(), october.getId()));
        assertFalse(taskRepository.existsByWorkspaceIdAndPayrollPeriodId(ws.getId(), september.getId()));
        // FK RESTRICT: a period holding a task cannot be deleted.
        assertThrows(DataIntegrityViolationException.class,
                () -> payrollPeriodRepository.casDeleteOpen(october.getId(), october.getVersion()));
        assertEquals(1, payrollPeriodRepository.casDeleteOpen(september.getId(), september.getVersion()));
    }

    @Test
    void closeMove_relabelsWhatTheSnapshotDoesNotHold_detachesTheCancelledTasks_andCountsThem() {
        // Review fix (ka-final): Close keeps the snapshot's tasks and editor-less Completed ones, moves every other task that
        // can still be paid (a Completed task with an editor but no TASK item — a legacy snapshot cut at the payment — too),
        // and detaches the cancelled ones.
        Workspace ws = workspace("ra_close_move");
        User ed = user("ra_close_ed");
        PayrollPeriod from = period(ws, "From", PayrollPeriodStatus.LOCKED);
        PayrollPeriod to = period(ws, "To", PayrollPeriodStatus.OPEN);
        Task snapshotted = taskRepository.save(task(ws, from, ed, TaskStatusCatalog.COMPLETED, "1"));
        payrollPeriodItemRepository.save(item(ws, from, ed, PayrollPeriodItemKind.TASK, snapshotted.getId(), "1", null));
        Task completedLate = taskRepository.save(task(ws, from, ed, TaskStatusCatalog.COMPLETED, "1"));
        Task noEditor = taskRepository.save(task(ws, from, null, TaskStatusCatalog.COMPLETED, "1"));
        Task cancelledTask = task(ws, from, null, TaskStatusCatalog.CANCELLED, "1");
        cancelledTask.setIsArchived(true);   // cancel => archived (E2)
        Task cancelled = taskRepository.save(cancelledTask);
        Task running = taskRepository.save(task(ws, from, null, TaskStatusCatalog.IN_PROGRESS, "1"));
        Task waiting = taskRepository.save(task(ws, from, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, "1"));
        // On an OPEN period the same rule counts what a Close after a Lock now would move (no snapshot yet: a Completed
        // task with an editor would be snapshotted).
        Task openRunning = taskRepository.save(task(ws, to, ed, TaskStatusCatalog.IN_PROGRESS, "1"));
        taskRepository.save(task(ws, to, ed, TaskStatusCatalog.COMPLETED, "1"));
        taskRepository.save(task(ws, to, null, TaskStatusCatalog.CANCELLED, "1"));

        assertEquals(3, PayrollCloseRule.unfinishedCount(payrollPeriodItemRepository, ws.getId(), from.getId()));
        assertEquals(Map.of(from.getId(), 3L, to.getId(), 1L),
                PayrollCloseRule.unfinishedCounts(payrollPeriodItemRepository, ws.getId()));
        assertEquals(java.util.stream.Stream.of(completedLate, running, waiting).map(Task::getId).sorted().toList(),
                PayrollCloseRule.idsToMove(payrollPeriodItemRepository, ws.getId(), from.getId()));
        assertEquals(List.of(cancelled.getId()), PayrollCloseRule.idsToDetach(payrollPeriodItemRepository, ws.getId(),
                from.getId()));

        assertEquals(3, PayrollCloseRule.move(payrollPeriodItemRepository, ws.getId(), from.getId(), to.getId()));
        assertEquals(1, PayrollCloseRule.detach(payrollPeriodItemRepository, ws.getId(), from.getId()));
        assertEquals(from.getId(), reload(snapshotted).getPayrollPeriodId());
        assertEquals(from.getId(), reload(noEditor).getPayrollPeriodId());
        assertEquals(to.getId(), reload(completedLate).getPayrollPeriodId());
        assertEquals(to.getId(), reload(running).getPayrollPeriodId());
        assertEquals(1, reload(running).getVersion());
        assertEquals(to.getId(), reload(waiting).getPayrollPeriodId());
        assertNull(reload(cancelled).getPayrollPeriodId());
        assertEquals(1, reload(cancelled).getVersion());
        assertEquals(0, reload(snapshotted).getVersion());
        assertEquals(0, PayrollCloseRule.unfinishedCount(payrollPeriodItemRepository, ws.getId(), from.getId()));
        assertEquals(to.getId(), reload(openRunning).getPayrollPeriodId());

        Task orphan = taskRepository.save(task(ws, null, null, TaskStatusCatalog.IN_PROGRESS, "1"));
        assertEquals(1, taskRepository.countByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalse(ws.getId()));
        assertEquals(List.of(orphan.getId()), taskRepository
                .findByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalseOrderByCreatedAtDescIdDesc(ws.getId()).stream()
                .map(Task::getId).toList());
    }

    @Test
    void periodSumsAndSnapshotRows_countOnlyThatPeriod() {
        Workspace ws = workspace("ra_sums");
        User ed = user("ra_sums_ed");
        PayrollPeriod a = period(ws, "A", PayrollPeriodStatus.OPEN);
        PayrollPeriod b = period(ws, "B", PayrollPeriodStatus.OPEN);
        taskRepository.save(task(ws, a, ed, TaskStatusCatalog.COMPLETED, "100"));
        Task archivedDone = task(ws, a, ed, TaskStatusCatalog.COMPLETED, "50");
        archivedDone.setIsArchived(true);
        taskRepository.save(archivedDone);
        taskRepository.save(task(ws, a, ed, TaskStatusCatalog.IN_PROGRESS, "70"));
        taskRepository.save(task(ws, a, null, TaskStatusCatalog.COMPLETED, "40"));
        taskRepository.save(task(ws, b, ed, TaskStatusCatalog.COMPLETED, "1000"));

        List<TaskRepository.AssigneeRevenueProjection> sums = taskRepository.sumValueByAssigneeIdForStatusesInPeriod(
                ws.getId(), a.getId(), TaskStatusCatalog.SALARY_COMPLETED);
        assertEquals(1, sums.size());
        assertEquals(0, new BigDecimal("150").compareTo(sums.get(0).getTotalValue()));
        assertEquals(2L, sums.get(0).getTaskCount());
        assertEquals(1, taskRepository.sumPayByAssigneeIdAndCurrencyForStatusesInPeriod(ws.getId(), a.getId(),
                TaskStatusCatalog.SALARY_COMPLETED).size());

        List<TaskRepository.PayrollSnapshotRow> snapshot = taskRepository.findPayrollSnapshotRows(ws.getId(), a.getId(),
                TaskStatusCatalog.SALARY_COMPLETED);
        assertEquals(2, snapshot.size(), "completed with an editor, archived included");
        assertTrue(snapshot.stream().allMatch(r -> ed.getId().equals(r.getAssigneeId()) && r.getCompletedAt() != null),
                "completedAt is stamped by the V48 trigger on insert");
    }

    @Test
    void periodTransitions_areCasOnStatusAndVersion() {
        Workspace ws = workspace("ra_cas");
        PayrollPeriod p = period(ws, "November 2026", PayrollPeriodStatus.OPEN);
        LocalDateTime now = LocalDateTime.now().withNano(0);

        assertEquals(0, payrollPeriodRepository.casClose(p.getId(), now, "admin", 0), "OPEN cannot be closed");
        assertEquals(0, payrollPeriodRepository.casLock(p.getId(), now, "admin", 7), "stale version");
        assertEquals(1, payrollPeriodRepository.casLock(p.getId(), now, "admin", 0));
        PayrollPeriod locked = payrollPeriodRepository.findById(p.getId()).orElseThrow();
        assertEquals(PayrollPeriodStatus.LOCKED, locked.getStatus());
        assertEquals("admin", locked.getLockedById());
        assertEquals(1, locked.getVersion());
        assertEquals(0, payrollPeriodRepository.casLock(p.getId(), now, "admin", 1), "already LOCKED");

        assertEquals(1, payrollPeriodRepository.casUnlock(p.getId(), now, 1));
        PayrollPeriod reopened = payrollPeriodRepository.findById(p.getId()).orElseThrow();
        assertEquals(PayrollPeriodStatus.OPEN, reopened.getStatus());
        assertNull(reopened.getLockedAt());

        assertEquals(1, payrollPeriodRepository.casLock(p.getId(), now, "admin", 2));
        assertEquals(1, payrollPeriodRepository.casClose(p.getId(), now, "admin", 3));
        PayrollPeriod closed = payrollPeriodRepository.findById(p.getId()).orElseThrow();
        assertEquals(PayrollPeriodStatus.CLOSED, closed.getStatus());
        assertNotNull(closed.getClosedAt());
        assertEquals(0, payrollPeriodRepository.casUnlock(p.getId(), now, 4), "CLOSED never reopens");
        assertEquals(0, payrollPeriodRepository.casDeleteOpen(p.getId(), 4), "only an OPEN period is deleted");

        assertEquals(1, payrollPeriodRepository.casRename(p.getId(), "Nov 2026 (final)", now, 4));
        assertEquals("Nov 2026 (final)", payrollPeriodRepository.findById(p.getId()).orElseThrow().getName());
        assertEquals(PayrollPeriodStatus.CLOSED, payrollPeriodRepository.findById(p.getId()).orElseThrow().getStatus(),
                "a rename never reopens");
    }

    @Test
    void periodNames_areUniquePerWorkspaceIgnoringCase() {
        Workspace ws = workspace("ra_names");
        Workspace other = workspace("ra_names_other");
        PayrollPeriod september = period(ws, "September 2026", PayrollPeriodStatus.OPEN);
        period(other, "September 2026", PayrollPeriodStatus.OPEN);

        assertTrue(payrollPeriodRepository.existsByWorkspaceIdAndNameIgnoreCase(ws.getId(), "SEPTEMBER 2026"));
        assertFalse(payrollPeriodRepository.existsOtherByWorkspaceIdAndNameIgnoreCase(ws.getId(), "september 2026",
                september.getId()));
        assertThrows(DataIntegrityViolationException.class, () -> period(ws, "september 2026", PayrollPeriodStatus.OPEN));
    }

    @Test
    void portAdapters_readTheNewestPeriods_andStayInsideTheWorkspace() throws Exception {
        Workspace ws = workspace("ra_port");
        Workspace other = workspace("ra_port_other");
        User ed = user("ra_port_ed");
        assertTrue(payrollPeriodQuery.newestOpenPeriodId(ws.getId()).isEmpty());

        PayrollPeriod older = period(ws, "September 2026", PayrollPeriodStatus.LOCKED);
        rank(ws, older, ed, "D");
        Thread.sleep(5);
        PayrollPeriod open1 = period(ws, "October 2026", PayrollPeriodStatus.OPEN);
        Thread.sleep(5);
        PayrollPeriod open2 = period(ws, "November 2026", PayrollPeriodStatus.OPEN);
        PayrollPeriod foreign = period(other, "Foreign", PayrollPeriodStatus.OPEN);

        assertEquals(Optional.of(open2.getId()), payrollPeriodQuery.newestOpenPeriodId(ws.getId()));
        assertEquals(List.of("November 2026", "October 2026", "September 2026"),
                payrollPeriodQuery.listPeriods(ws.getId()).stream().map(PayrollPeriodQuery.PeriodRef::name).toList());
        PayrollPeriodQuery.PeriodState state = payrollPeriodQuery.stateOf(older.getId(), ws.getId()).orElseThrow();
        assertEquals(PayrollPeriodQuery.PeriodStatus.LOCKED, state.status());
        assertFalse(state.isOpen());
        assertTrue(payrollPeriodQuery.stateOf(foreign.getId(), ws.getId()).isEmpty(), "another workspace's period: unknown");
        assertTrue(payrollPeriodQuery.stateOf(UUID.randomUUID().toString(), ws.getId()).isEmpty());

        // Rank: the newest LOCKED/CLOSED period; OPEN periods are not graded.
        assertEquals("D", monthlyRankQuery.latestRankFor(ed.getId(), ws.getId()));
        Thread.sleep(5);
        PayrollPeriod newerLocked = period(ws, "December 2026", PayrollPeriodStatus.CLOSED);
        assertNull(monthlyRankQuery.latestRankFor(ed.getId(), ws.getId()), "not graded in the newest graded period");
        rank(ws, newerLocked, ed, "A");
        assertEquals("A", monthlyRankQuery.latestRankFor(ed.getId(), ws.getId()));

        // Money gate.
        assertEquals(Optional.of(PayrollCycleGateQuery.Closure.CYCLE_LOCKED), payrollCycleGateQuery.moneyEditClosure(older.getId(), null));
        assertEquals(Optional.empty(), payrollCycleGateQuery.moneyEditClosure(open1.getId(), ed.getId()));
        assertEquals(Optional.empty(), payrollCycleGateQuery.moneyEditClosure(null, ed.getId()));
        payrollRepository.save(Payroll.builder().userId(ed.getId()).payrollPeriodId(open1.getId()).workspaceId(ws.getId())
                .baseSalary(BigDecimal.ONE).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.ONE).status(Payroll.STATUS_PAID)
                .paidAt(LocalDateTime.now()).build());
        assertEquals(Optional.of(PayrollCycleGateQuery.Closure.ASSIGNEE_PAID), payrollCycleGateQuery.moneyEditClosure(open1.getId(), ed.getId()));
        assertEquals(Optional.empty(), payrollCycleGateQuery.moneyEditClosure(open1.getId(), null));
    }

    @Test
    void periodItems_oneTaskItemPerTask_oneAdjustmentPerSource_andTotalsPerEditor() {
        Workspace ws = workspace("ra_items");
        User ed = user("ra_items_ed");
        PayrollPeriod september = period(ws, "September 2026", PayrollPeriodStatus.LOCKED);
        PayrollPeriod october = period(ws, "October 2026", PayrollPeriodStatus.OPEN);
        PayrollPeriodItem item = payrollPeriodItemRepository.save(item(ws, september, ed, PayrollPeriodItemKind.TASK, "t1", "100", null));
        payrollPeriodItemRepository.save(item(ws, september, ed, PayrollPeriodItemKind.TASK, "t2", "50", null));
        assertThrows(DataIntegrityViolationException.class,
                () -> payrollPeriodItemRepository.save(item(ws, october, ed, PayrollPeriodItemKind.TASK, "t1", "1", null)));

        PayrollPeriodItem makeUp = payrollPeriodItemRepository.save(item(ws, october, ed, PayrollPeriodItemKind.ADJUSTMENT, null, "-20",
                item.getId()));
        assertNotNull(makeUp.getCreatedAt());
        assertThrows(DataIntegrityViolationException.class, () -> payrollPeriodItemRepository.save(
                item(ws, october, ed, PayrollPeriodItemKind.ADJUSTMENT, null, "-20", item.getId())));
        assertTrue(payrollPeriodItemRepository.existsAdjustmentAgainstPeriod(ws.getId(), september.getId()));
        assertFalse(payrollPeriodItemRepository.existsAdjustmentAgainstPeriod(ws.getId(), october.getId()));
        assertEquals(Optional.of(makeUp.getId()), payrollPeriodItemRepository
                .findBySourceItemIdAndKind(item.getId(), PayrollPeriodItemKind.ADJUSTMENT).map(PayrollPeriodItem::getId));
        // The source item cannot go while the adjustment points at it (unlocking September would delete it).
        assertThrows(DataIntegrityViolationException.class, () -> payrollPeriodItemRepository
                .deleteByWorkspaceIdAndPayrollPeriodIdAndKind(ws.getId(), september.getId(), PayrollPeriodItemKind.TASK));

        Map<String, PayrollPeriodItemRepository.AssigneeItemTotals> totals = payrollPeriodItemRepository
                .sumByAssigneeForPeriod(ws.getId(), september.getId()).stream()
                .collect(Collectors.toMap(PayrollPeriodItemRepository.AssigneeItemTotals::getAssigneeId, t -> t));
        assertEquals(0, new BigDecimal("150").compareTo(totals.get(ed.getId()).getTaskTotal()));
        assertEquals(0, BigDecimal.ZERO.compareTo(totals.get(ed.getId()).getAdjustmentTotal()));
        assertEquals(2L, totals.get(ed.getId()).getTaskCount());
        assertEquals(0, new BigDecimal("-20").compareTo(payrollPeriodItemRepository.sumValueVndForAssignee(ws.getId(),
                october.getId(), ed.getId())));
        assertEquals(0, BigDecimal.ZERO.compareTo(payrollPeriodItemRepository.sumValueVndForAssignee(ws.getId(),
                october.getId(), "nobody")));
        assertEquals(1, payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(
                ws.getId(), october.getId(), ed.getId()).size());
    }

    @Test
    void payrollRows_onePaidPerEditorAndPeriod_revertedRowsStayBeside() {
        Workspace ws = workspace("ra_paid");
        User ed = user("ra_paid_ed");
        PayrollPeriod p = period(ws, "September 2026", PayrollPeriodStatus.LOCKED);
        Payroll first = payrollRepository.save(payroll(ws, p, ed, Payroll.STATUS_PAID));
        first.setStatus(Payroll.STATUS_REVERTED);
        first.setRevertedAt(LocalDateTime.now());
        first.setRevertedById("admin");
        first.setRevertReason("wrong base");
        payrollRepository.save(first);
        Payroll second = payroll(ws, p, ed, Payroll.STATUS_PAID);
        second.setComputedBase(BigDecimal.ONE);
        second.setBaseSalary(new BigDecimal("2"));
        second.setTotalAmount(new BigDecimal("2"));
        second.setBaseOverrideReason("bonus agreed by phone");
        payrollRepository.save(second);
        assertThrows(DataIntegrityViolationException.class, () -> payrollRepository.save(payroll(ws, p, ed, Payroll.STATUS_PAID)));

        assertEquals(2, payrollRepository.findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(ws.getId(), p.getId(),
                ed.getId()).size());
        assertEquals(Optional.of(second.getId()), payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(p.getId(),
                ed.getId(), Payroll.STATUS_PAID).map(Payroll::getId));
        assertTrue(payrollRepository.existsByWorkspaceIdAndPayrollPeriodIdAndStatus(ws.getId(), p.getId(), Payroll.STATUS_REVERTED));
    }

    @Test
    void bonusTiers_replaceAllInOneTransaction() {
        Profile profile = profileRepository.save(Profile.builder().name("ra_tiers_" + UUID.randomUUID()).build());
        bonusTierRepository.save(BonusTier.builder().profileId(profile.getId()).rank(1).percent(new BigDecimal("10")).build());
        bonusTierRepository.save(BonusTier.builder().profileId(profile.getId()).rank(2).percent(new BigDecimal("5")).build());

        transactionTemplate.executeWithoutResult(tx -> {
            bonusTierRepository.deleteByProfileId(profile.getId());
            for (int rank = 1; rank <= 3; rank++) {
                bonusTierRepository.save(BonusTier.builder().profileId(profile.getId()).rank(rank)
                        .percent(BigDecimal.valueOf(rank)).enabled(rank != 3).build());
            }
        });

        List<BonusTier> tiers = bonusTierRepository.findByProfileIdOrderByRankAsc(profile.getId());
        assertEquals(List.of(1, 2, 3), tiers.stream().map(BonusTier::getRank).toList());
        assertEquals(0, BigDecimal.ONE.compareTo(tiers.get(0).getPercent()));
        assertFalse(tiers.get(2).getEnabled());
        assertThrows(DataIntegrityViolationException.class, () -> bonusTierRepository.save(
                BonusTier.builder().profileId(profile.getId()).rank(11).build()));
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Workspace workspace(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private User user(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private PayrollPeriod period(Workspace ws, String name, PayrollPeriodStatus status) {
        LocalDateTime now = LocalDateTime.now();
        return payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId()).profileId(ws.getProfileId())
                .name(name).status(status)
                .lockedAt(status.isLockedOrClosed() ? now : null)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null)
                .build());
    }

    private Task task(Workspace ws, PayrollPeriod period, User assignee, String status, String value) {
        return Task.builder().title("T_" + UUID.randomUUID()).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .payrollPeriodId(period != null ? period.getId() : null).assigneeId(assignee != null ? assignee.getId() : null)
                .status(status).value(new BigDecimal(value)).isArchived(false).isPenalized(false).version(0).build();
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private void rank(Workspace ws, PayrollPeriod period, User user, String letter) {
        monthlyRankRepository.save(MonthlyRank.builder().userId(user.getId()).workspaceId(ws.getId())
                .payrollPeriodId(period.getId()).rank(letter).build());
    }

    private static PayrollPeriodItem item(Workspace ws, PayrollPeriod period, User user, PayrollPeriodItemKind kind, String taskId,
                                          String value, String sourceItemId) {
        return PayrollPeriodItem.builder().workspaceId(ws.getId()).payrollPeriodId(period.getId()).kind(kind).taskId(taskId)
                .assigneeId(user.getId()).valueVnd(new BigDecimal(value)).sourceItemId(sourceItemId)
                .reason(kind == PayrollPeriodItemKind.ADJUSTMENT ? "changed after lock" : null).build();
    }

    private static Payroll payroll(Workspace ws, PayrollPeriod period, User user, String status) {
        return Payroll.builder().userId(user.getId()).payrollPeriodId(period.getId()).workspaceId(ws.getId())
                .profileId(ws.getProfileId()).baseSalary(BigDecimal.ONE).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.ONE)
                .status(status).paidAt(LocalDateTime.now()).build();
    }
}
