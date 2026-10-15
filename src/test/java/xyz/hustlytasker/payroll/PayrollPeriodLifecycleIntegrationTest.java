package xyz.hustlytasker.payroll;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollPeriodNames;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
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
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.1, §2.4, §4.5, §5) — the period lifecycle end to end on Postgres, through the
 * HTTP routes: CRUD and names, OPEN → LOCKED (snapshot + ranks + tiered bonuses) → CLOSED, two OPEN periods side by side,
 * the snapshot's folder path, Unlock refusals (PAID, adjustment pointing in), Close with unfinished tasks (1605) and with
 * {@code moveUnfinishedTo}, task edits after Close leave the snapshot alone, bonus tier validation (1596), foreign period
 * (1603). Concurrent Locks: {@code PayrollBonusCalculationRaceIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollPeriodLifecycleIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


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

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired ProjectFolderRepository projectFolderRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired PayrollRepository payrollRepository;
    @Autowired MonthlyRankRepository monthlyRankRepository;
    @Autowired MonthlyBonusRepository monthlyBonusRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void lifecycle_crudNames_openLockedClosed_quickTotals_andTheMoveOfUnfinishedTasks() throws Exception {
        Tenant t = tenant("ra_life");
        User a = editor(t, "ed_a");
        User b = editor(t, "ed_b");

        String october = createPeriod(t, "Period A").path("id").asString();
        expectError(post(base(t) + "/periods").content(json(Map.of("name", "  period a "))), t, 400, 1606);

        // Blank name = the suggestion: the month after the newest period's month (created now), in English.
        JsonNode suggested = createPeriod(t, "  ");
        String expectedSuggestion = PayrollPeriodNames.monthName(YearMonth.now().plusMonths(1));
        assertEquals(expectedSuggestion, suggested.path("name").asString());
        String spare = suggested.path("id").asString();
        assertEquals("Spare", call(patch(base(t) + "/periods/" + spare).content(json(Map.of("name", "Spare"))), t)
                .path("name").asString());
        expectError(patch(base(t) + "/periods/" + spare).content(json(Map.of("name", "PERIOD A"))), t, 400, 1606);
        call(delete(base(t) + "/periods/" + spare), t);
        assertFalse(payrollPeriodRepository.existsById(spare));
        expectError(delete(base(t) + "/periods/" + spare), t, 404, 1603);

        PayrollPeriod oct = payrollPeriodRepository.findById(october).orElseThrow();
        Task doneA = taskRepository.save(task(t, oct, a, TaskStatusCatalog.COMPLETED, "100"));
        Task doneB = taskRepository.save(task(t, oct, b, TaskStatusCatalog.COMPLETED, "300"));
        Task running = taskRepository.save(task(t, oct, a, TaskStatusCatalog.IN_PROGRESS, "70"));
        Task cancelled = taskRepository.save(task(t, oct, b, TaskStatusCatalog.CANCELLED, "50"));
        expectError(delete(base(t) + "/periods/" + october), t, 400, 1609);

        JsonNode list = call(get(base(t) + "/periods"), t);
        JsonNode octRow = row(list, october);
        assertEquals(4, octRow.path("taskCount").asInt());
        assertEquals(2, octRow.path("completedTaskCount").asInt());
        assertEquals(1, octRow.path("unfinishedTaskCount").asInt(), "what Close would move: the running task (not the cancelled)");
        assertEquals(0, new BigDecimal("400").compareTo(octRow.path("payTotalVnd").decimalValue()));
        assertEquals(october, list.path("defaultPeriodId").asString());
        // An editor sees the periods and the counts, never the money.
        JsonNode editorList = call(get(base(t) + "/periods"), bearer(a));
        assertTrue(row(editorList, october).path("payTotalVnd").isNull());
        assertTrue(editorList.path("tasksWithoutPeriodCount").isNull());

        // Lock: OPEN -> LOCKED, snapshot of the two Completed tasks; a second Lock is 1197.
        JsonNode locked = call(post(base(t) + "/periods/" + october + "/bonus"), t);
        assertEquals("LOCKED", locked.path("period").path("status").asString());
        assertEquals(2, locked.path("snapshotTaskCount").asInt());
        assertEquals(List.of(b.getId(), a.getId()), ids(locked.path("editors"), "userId"));
        expectError(post(base(t) + "/periods/" + october + "/bonus"), t, 400, 1197);
        expectError(delete(base(t) + "/periods/" + october), t, 400, 1609);

        // Unlock -> OPEN, snapshot gone; Lock again.
        assertEquals("OPEN", call(delete(base(t) + "/periods/" + october + "/bonus"), t).path("status").asString());
        assertTrue(payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(t.ws.getId(), october,
                PayrollPeriodItemKind.TASK).isEmpty());
        expectError(delete(base(t) + "/periods/" + october + "/bonus"), t, 400, 1355);
        call(post(base(t) + "/periods/" + october + "/bonus"), t);

        // Close: reviewed required; the unfinished task (in progress) needs a target; the cancelled one is detached.
        expectError(post(base(t) + "/periods/" + october + "/close").content(json(Map.of("reviewed", false))), t, 400, 400);
        expectError(post(base(t) + "/periods/" + october + "/close").content(json(Map.of("reviewed", true))), t, 400, 1605);
        String november = createPeriod(t, "November 2026").path("id").asString();
        Map<String, Object> closeBody = new HashMap<>();
        closeBody.put("reviewed", true);
        closeBody.put("moveUnfinishedTo", november);
        JsonNode closed = call(post(base(t) + "/periods/" + october + "/close").content(json(closeBody)), t);
        assertEquals("CLOSED", closed.path("period").path("status").asString());
        assertEquals(1, closed.path("movedTaskCount").asInt());
        assertEquals(november, closed.path("movedToPeriodId").asString());
        assertEquals(1, closed.path("detachedTaskCount").asInt());
        assertEquals(List.of(b.getId(), a.getId()), ids(closed.path("unpaidEditors"), "userId"), "unpaid: largest total first");
        assertEquals(0, new BigDecimal("300").compareTo(closed.path("unpaidEditors").get(0).path("totalVnd").decimalValue()));

        Task movedRunning = taskRepository.findById(running.getId()).orElseThrow();
        assertEquals(november, movedRunning.getPayrollPeriodId());
        assertEquals(running.getVersion() + 1, movedRunning.getVersion(), "the relabel is a versioned write");
        assertNull(taskRepository.findById(cancelled.getId()).orElseThrow().getPayrollPeriodId(),
                "a cancelled task leaves the period at Close (a restored one shows in Tasks without a period)");
        assertEquals(october, taskRepository.findById(doneA.getId()).orElseThrow().getPayrollPeriodId());
        assertEquals(october, taskRepository.findById(doneB.getId()).orElseThrow().getPayrollPeriodId());

        // CLOSED for good: no second Close, no Unlock, no Lock; rename still works (a label).
        expectError(post(base(t) + "/periods/" + october + "/close").content(json(Map.of("reviewed", true))), t, 400, 1197);
        expectError(delete(base(t) + "/periods/" + october + "/bonus"), t, 400, 1197);
        expectError(post(base(t) + "/periods/" + october + "/bonus"), t, 400, 1197);
        assertEquals("Oct 2026 (closed)", call(patch(base(t) + "/periods/" + october)
                .content(json(Map.of("name", "Oct 2026 (closed)"))), t).path("name").asString());
        assertEquals(PayrollPeriodStatus.CLOSED, payrollPeriodRepository.findById(october).orElseThrow().getStatus());
    }

    @Test
    void twoOpenPeriods_sideBySide_eachLockHasItsOwnSnapshotRanksAndBonuses() throws Exception {
        Tenant t = tenant("ra_two");
        User a = editor(t, "ed_a");
        User b = editor(t, "ed_b");
        call(patch("/api/v1/profiles/" + t.profile.getId() + "/bonus-config").content(json(Map.of("tiers", List.of(
                Map.of("rank", 1, "enabled", true, "percent", 10))))), t);

        PayrollPeriod p1 = payrollPeriodRepository.findById(createPeriod(t, "P1").path("id").asString()).orElseThrow();
        PayrollPeriod p2 = payrollPeriodRepository.findById(createPeriod(t, "P2").path("id").asString()).orElseThrow();
        taskRepository.save(task(t, p1, a, TaskStatusCatalog.COMPLETED, "100"));
        taskRepository.save(task(t, p2, a, TaskStatusCatalog.COMPLETED, "1000"));
        taskRepository.save(task(t, p2, b, TaskStatusCatalog.COMPLETED, "500"));

        JsonNode lock1 = call(post(base(t) + "/periods/" + p1.getId() + "/bonus"), t);
        assertEquals(1, lock1.path("snapshotTaskCount").asInt());
        assertEquals(0, BigDecimal.TEN.compareTo(lock1.path("bonuses").get(0).path("bonusAmount").decimalValue()));
        assertEquals("OPEN", payrollPeriodRepository.findById(p2.getId()).orElseThrow().getStatus().name(), "P2 untouched");

        JsonNode lock2 = call(post(base(t) + "/periods/" + p2.getId() + "/bonus"), t);
        assertEquals(2, lock2.path("snapshotTaskCount").asInt());
        assertEquals(a.getId(), lock2.path("bonuses").get(0).path("userId").asString());
        assertEquals(0, new BigDecimal("100").compareTo(lock2.path("bonuses").get(0).path("bonusAmount").decimalValue()));

        assertEquals(1, monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(t.ws.getId(), p1.getId()).size());
        assertEquals(2, monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(t.ws.getId(), p2.getId()).size());
        MonthlyRank aInP2 = monthlyRankRepository.findByPayrollPeriodIdAndUserId(p2.getId(), a.getId()).orElseThrow();
        assertEquals(0, new BigDecimal("1000").compareTo(aInP2.getBaseVnd()));
        assertEquals(1, aInP2.getTotalTasks());
        assertEquals(1, monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(t.ws.getId(), p1.getId()).size());

        JsonNode list = call(get(base(t) + "/periods"), t);
        assertEquals(0, new BigDecimal("100").compareTo(row(list, p1.getId()).path("payTotalVnd").decimalValue()));
        assertEquals(0, new BigDecimal("1500").compareTo(row(list, p2.getId()).path("payTotalVnd").decimalValue()));
        assertEquals(0, BigDecimal.TEN.compareTo(row(list, p1.getId()).path("bonusTotalVnd").decimalValue()));
        assertEquals(0, new BigDecimal("100").compareTo(row(list, p2.getId()).path("bonusTotalVnd").decimalValue()));
    }

    @Test
    void lockSnapshot_holdsEachTaskWithItsBrandProjectSubFolderPath() throws Exception {
        Tenant t = tenant("ra_snap");
        User a = editor(t, "ed_a");
        Client brand = client(t, "Ronda", null);
        Client project = client(t, "Tháng 10", brand.getId());
        ProjectFolder folder = projectFolderRepository.save(ProjectFolder.builder().workspaceId(t.ws.getId())
                .clientId(project.getId()).name("Edit").createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build());
        PayrollPeriod p = payrollPeriodRepository.findById(createPeriod(t, "October 2026").path("id").asString()).orElseThrow();

        LocalDateTime doneAt = LocalDateTime.of(2026, 11, 8, 14, 30);
        Task inFolder = task(t, p, a, TaskStatusCatalog.COMPLETED, "8000000");
        inFolder.setClientId(project.getId());
        inFolder.setProjectFolderId(folder.getId());
        inFolder.setEditorCurrency("USD");
        inFolder.setEditorAmount(new BigDecimal("320"));
        inFolder = taskRepository.save(inFolder);
        // completedAt is written only by the V48 trigger (insert = now); back-date it in SQL like a task finished on 8/11.
        jdbcTemplate.update("UPDATE \"Task\" SET \"completedAt\" = ? WHERE id = ?", doneAt, inFolder.getId());
        Task onBrand = task(t, p, a, TaskStatusCatalog.COMPLETED, "4500000");
        onBrand.setClientId(brand.getId());
        onBrand = taskRepository.save(onBrand);
        Task archived = task(t, p, a, TaskStatusCatalog.COMPLETED, "10");
        archived.setIsArchived(true);
        archived = taskRepository.save(archived);
        taskRepository.save(task(t, p, null, TaskStatusCatalog.COMPLETED, "999"));        // no editor: not paid
        taskRepository.save(task(t, p, a, TaskStatusCatalog.CANCELLED, "999"));           // cancelled: not paid

        call(post(base(t) + "/periods/" + p.getId() + "/bonus"), t);

        List<PayrollPeriodItem> items = payrollPeriodItemRepository
                .findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(t.ws.getId(), p.getId());
        assertEquals(3, items.size(), "Completed with an editor, archived included");
        Map<String, PayrollPeriodItem> byTask = new HashMap<>();
        items.forEach(i -> byTask.put(i.getTaskId(), i));

        PayrollPeriodItem i1 = byTask.get(inFolder.getId());
        assertEquals(PayrollPeriodItemKind.TASK, i1.getKind());
        assertEquals(a.getId(), i1.getAssigneeId());
        assertEquals(0, new BigDecimal("8000000").compareTo(i1.getValueVnd()));
        assertEquals("USD", i1.getEditorCurrency());
        assertEquals(0, new BigDecimal("320").compareTo(i1.getEditorAmount()));
        assertEquals(inFolder.getTitle(), i1.getTitle());
        assertEquals(project.getId(), i1.getClientId());
        assertEquals("Tháng 10", i1.getClientName());
        assertEquals("Ronda", i1.getBrandName());
        assertEquals("Tháng 10", i1.getProjectName());
        assertEquals(folder.getId(), i1.getProjectFolderId());
        assertEquals("Edit", i1.getProjectFolderName());
        assertEquals(doneAt, i1.getCompletedAt());
        assertFalse(i1.getReconstructed());
        assertEquals(t.admin.getId(), i1.getCreatedById());

        PayrollPeriodItem i2 = byTask.get(onBrand.getId());
        assertEquals("Ronda", i2.getClientName());
        assertEquals("Ronda", i2.getBrandName());
        assertNull(i2.getProjectName(), "a task hanging off the Brand has no Project");
        assertNull(i2.getProjectFolderName());
        assertTrue(byTask.containsKey(archived.getId()));

        // Renaming the folder later does not touch the snapshot (names as they were at Lock).
        folder.setName("Edit v2");
        folder.setUpdatedAt(LocalDateTime.now());
        projectFolderRepository.save(folder);
        assertEquals("Edit", payrollPeriodItemRepository.findById(i1.getId()).orElseThrow().getProjectFolderName());
    }

    @Test
    void unlock_refusedWhilePaid_allowedAfterRevert_refusedWhenAnAdjustmentPointsIn() throws Exception {
        Tenant t = tenant("ra_unlock");
        User a = editor(t, "ed_a");
        PayrollPeriod p = payrollPeriodRepository.findById(createPeriod(t, "September 2026").path("id").asString()).orElseThrow();
        taskRepository.save(task(t, p, a, TaskStatusCatalog.COMPLETED, "100"));
        call(post(base(t) + "/periods/" + p.getId() + "/bonus"), t);

        Payroll paid = payrollRepository.save(Payroll.builder().userId(a.getId()).payrollPeriodId(p.getId())
                .workspaceId(t.ws.getId()).profileId(t.profile.getId()).baseSalary(new BigDecimal("100")).bonus(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("100")).status(Payroll.STATUS_PAID).paidAt(LocalDateTime.now()).build());
        expectError(delete(base(t) + "/periods/" + p.getId() + "/bonus"), t, 400, 1357);

        paid.setStatus(Payroll.STATUS_REVERTED);
        paid.setRevertedAt(LocalDateTime.now());
        paid.setRevertedById(t.admin.getId());
        paid.setRevertReason("wrong amount");
        payrollRepository.save(paid);
        assertEquals("OPEN", call(delete(base(t) + "/periods/" + p.getId() + "/bonus"), t).path("status").asString(),
                "a REVERTED row does not hold the period");
        call(post(base(t) + "/periods/" + p.getId() + "/bonus"), t);

        // An adjustment in another (OPEN) period made up a change of this period's item -> Unlock refused (plan §5 H4).
        PayrollPeriod q = payrollPeriodRepository.findById(createPeriod(t, "October 2026").path("id").asString()).orElseThrow();
        PayrollPeriodItem source = payrollPeriodItemRepository
                .findByWorkspaceIdAndPayrollPeriodIdAndKind(t.ws.getId(), p.getId(), PayrollPeriodItemKind.TASK).get(0);
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(q.getId()).workspaceId(t.ws.getId())
                .kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(a.getId()).valueVnd(new BigDecimal("20"))
                .reason("value raised after lock").sourceItemId(source.getId()).build());
        expectError(delete(base(t) + "/periods/" + p.getId() + "/bonus"), t, 400, 1357);
        assertEquals(PayrollPeriodStatus.LOCKED, payrollPeriodRepository.findById(p.getId()).orElseThrow().getStatus());
        assertEquals(1, payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(t.ws.getId(), p.getId(),
                PayrollPeriodItemKind.TASK).size(), "nothing deleted");
    }

    /**
     * Review fix (ka-final): a Completed task with an editor that the snapshot does not hold (what V82 leaves out of a legacy
     * snapshot — completed after the editor's payment) is not kept at Close, where it would never be paid: it moves to the
     * next period, whose Lock pays it. Editor-less Completed tasks stay; cancelled ones are detached.
     */
    @Test
    void close_movesACompletedTaskTheSnapshotDoesNotHold_soTheNextPeriodPaysIt() throws Exception {
        Tenant t = tenant("ra_close_late");
        User a = editor(t, "ed_a");
        PayrollPeriod sep = payrollPeriodRepository.findById(createPeriod(t, "September 2026").path("id").asString()).orElseThrow();
        Task paid = taskRepository.save(task(t, sep, a, TaskStatusCatalog.COMPLETED, "100"));
        Task noEditor = taskRepository.save(task(t, sep, null, TaskStatusCatalog.COMPLETED, "40"));
        call(post(base(t) + "/periods/" + sep.getId() + "/bonus"), t);
        // Written straight into the LOCKED period, as V82 leaves a legacy period: Completed, with an editor, no TASK item.
        Task late = taskRepository.save(task(t, sep, a, TaskStatusCatalog.COMPLETED, "60"));
        Task cancelledTask = task(t, sep, a, TaskStatusCatalog.CANCELLED, "30");
        cancelledTask.setIsArchived(true);
        Task cancelled = taskRepository.save(cancelledTask);

        JsonNode detail = call(get(base(t) + "/periods/" + sep.getId()), t);
        assertEquals(1, detail.path("unfinishedTaskCount").asInt());
        assertEquals(1, row(call(get(base(t) + "/periods"), t), sep.getId()).path("unfinishedTaskCount").asInt());
        String october = createPeriod(t, "October 2026").path("id").asString();
        expectError(post(base(t) + "/periods/" + sep.getId() + "/close").content(json(Map.of("reviewed", true))), t, 400, 1605);

        JsonNode closed = call(post(base(t) + "/periods/" + sep.getId() + "/close")
                .content(json(Map.of("reviewed", true, "moveUnfinishedTo", october))), t);
        assertEquals(1, closed.path("movedTaskCount").asInt());
        assertEquals(1, closed.path("detachedTaskCount").asInt());
        assertEquals(october, taskRepository.findById(late.getId()).orElseThrow().getPayrollPeriodId());
        assertEquals(sep.getId(), taskRepository.findById(paid.getId()).orElseThrow().getPayrollPeriodId());
        assertEquals(sep.getId(), taskRepository.findById(noEditor.getId()).orElseThrow().getPayrollPeriodId());
        assertNull(taskRepository.findById(cancelled.getId()).orElseThrow().getPayrollPeriodId());

        JsonNode octoberLock = call(post(base(t) + "/periods/" + october + "/bonus"), t);
        assertEquals(1, octoberLock.path("snapshotTaskCount").asInt());
        assertEquals(october, payrollPeriodItemRepository.findByTaskIdAndKind(late.getId(), PayrollPeriodItemKind.TASK)
                .orElseThrow().getPayrollPeriodId(), "paid once, in the next period");
    }

    @Test
    void taskEditsAfterClose_doNotChangeTheSnapshotOrThePeriodsPay() throws Exception {
        Tenant t = tenant("ra_after_close");
        User a = editor(t, "ed_a");
        User b = editor(t, "ed_b");
        PayrollPeriod p = payrollPeriodRepository.findById(createPeriod(t, "August 2026").path("id").asString()).orElseThrow();
        Task task = taskRepository.save(task(t, p, a, TaskStatusCatalog.COMPLETED, "100"));
        call(post(base(t) + "/periods/" + p.getId() + "/bonus"), t);
        call(post(base(t) + "/periods/" + p.getId() + "/close").content(json(Map.of("reviewed", true))), t);

        // Q2=A: the task may still change in a CLOSED period (value, editor, status) — the snapshot keeps the Lock's figures.
        Task changed = taskRepository.findById(task.getId()).orElseThrow();
        changed.setValue(new BigDecimal("999"));
        changed.setAssigneeId(b.getId());
        changed.setStatus(TaskStatusCatalog.IN_PROGRESS);
        taskRepository.save(changed);

        PayrollPeriodItem item = payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(t.ws.getId(), p.getId(),
                PayrollPeriodItemKind.TASK).get(0);
        assertEquals(0, new BigDecimal("100").compareTo(item.getValueVnd()));
        assertEquals(a.getId(), item.getAssigneeId());
        JsonNode row = row(call(get(base(t) + "/periods"), t), p.getId());
        assertEquals("CLOSED", row.path("status").asString());
        assertEquals(0, new BigDecimal("100").compareTo(row.path("payTotalVnd").decimalValue()), "a CLOSED period's pay = its snapshot");
        assertEquals(task.getPayrollPeriodId(), taskRepository.findById(task.getId()).orElseThrow().getPayrollPeriodId());
    }

    @Test
    void bonusTiers_validation1596_andTheListIsReplacedAsAWhole() throws Exception {
        Tenant t = tenant("ra_tiers");
        String route = "/api/v1/profiles/" + t.profile.getId() + "/bonus-config";
        assertEquals(0, call(get(route), t).path("tiers").size());

        expectError(patch(route).content(json(Map.of("tiers", List.of(Map.of("rank", 1, "enabled", true, "percent", 5),
                Map.of("rank", 1, "enabled", true, "percent", 3))))), t, 400, 1596);
        expectError(patch(route).content(json(Map.of("tiers", List.of(Map.of("rank", 11, "enabled", true, "percent", 5))))),
                t, 400, 1596);
        expectError(patch(route).content(json(Map.of("tiers", List.of(Map.of("rank", 2, "enabled", true, "percent", 100.5))))),
                t, 400, 1596);
        expectError(patch(route).content(json(Map.of())), t, 400, 1596);

        JsonNode saved = call(patch(route).content(json(Map.of("tiers", List.of(
                Map.of("rank", 3, "enabled", false, "percent", 2.5),
                Map.of("rank", 1, "enabled", true, "percent", 10))))), t);
        assertEquals(List.of(1, 3), ints(saved.path("tiers"), "rank"));
        assertEquals(10, saved.path("maxTiers").asInt());
        JsonNode replaced = call(patch(route).content(json(Map.of("tiers", List.of(
                Map.of("rank", 2, "enabled", true, "percent", 7))))), t);
        assertEquals(1, replaced.path("tiers").size());
        assertEquals(1, call(get(route), t).path("tiers").size());
        assertEquals(0, new BigDecimal("7").compareTo(call(get(route), t).path("tiers").get(0).path("percent").decimalValue()));
    }

    @Test
    void aPeriodOfAnotherWorkspace_is1603_andAStrangerGetsTheGeneric1103() throws Exception {
        Tenant mine = tenant("ra_mine");
        Tenant theirs = tenant("ra_theirs");
        String theirPeriod = createPeriod(theirs, "October 2026").path("id").asString();

        expectError(post(base(mine) + "/periods/" + theirPeriod + "/bonus"), mine, 404, 1603);
        expectError(delete(base(mine) + "/periods/" + theirPeriod + "/bonus"), mine, 404, 1603);
        expectError(patch(base(mine) + "/periods/" + theirPeriod).content(json(Map.of("name", "x"))), mine, 404, 1603);
        expectError(post(base(mine) + "/periods/" + theirPeriod + "/close").content(json(Map.of("reviewed", true))), mine, 404, 1603);
        expectError(get(base(theirs) + "/periods"), mine, 403, 1103);
        expectError(post(base(theirs) + "/periods/" + theirPeriod + "/bonus"), mine, 403, 1103);
        // A member who is not an admin cannot write.
        User member = editor(mine, "member");
        expectError(post(base(mine) + "/periods").content(json(Map.of("name", "x"))), bearer(member), 403, 1103);
    }

    // ---------------------------------------------------------------------------------------------------------------

    record Tenant(Profile profile, Workspace ws, User admin, String bearer) {
    }

    private Tenant tenant(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = user(tag + "_admin");
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId())
                .role(WorkspaceRole.ADMIN).build()));
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        return new Tenant(profile, ws, admin, bearer(admin));
    }

    private User editor(Tenant t, String tag) {
        User u = user(tag);
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(u.getId()).workspaceId(t.ws.getId())
                .role(WorkspaceRole.MEMBER).build()));
        return u;
    }

    private User user(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private String bearer(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    private Client client(Tenant t, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name).profileId(t.profile.getId()).status("ACTIVE").parentId(parentId)
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO)
                .updatedAt(LocalDateTime.now()).build());
    }

    private static Task task(Tenant t, PayrollPeriod period, User assignee, String status, String value) {
        return Task.builder().title("T_" + UUID.randomUUID()).workspaceId(t.ws.getId()).profileId(t.profile.getId())
                .payrollPeriodId(period.getId()).assigneeId(assignee != null ? assignee.getId() : null)
                .status(status).value(new BigDecimal(value))
                .completedAt(TaskStatusCatalog.COMPLETED.equals(status) ? LocalDateTime.now() : null)
                .isArchived(false).version(0).build();
    }

    private static String base(Tenant t) {
        return "/api/v1/workspaces/" + t.ws.getId() + "/payroll";
    }

    private JsonNode createPeriod(Tenant t, String name) throws Exception {
        return call(post(base(t) + "/periods").content(json(Map.of("name", name))), t);
    }

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Tenant t) throws Exception {
        return call(request, t.bearer);
    }

    private JsonNode call(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        MvcResult result = mockMvc.perform(request.with(csrf()).header("Authorization", bearer).contentType("application/json"))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(200, result.getResponse().getStatus(), body);
        return objectMapper.readTree(body).path("data");
    }

    private void expectError(MockHttpServletRequestBuilder request, Tenant t, int httpStatus, int code) throws Exception {
        expectError(request, t.bearer, httpStatus, code);
    }

    private void expectError(MockHttpServletRequestBuilder request, String bearer, int httpStatus, int code) throws Exception {
        MvcResult result = mockMvc.perform(request.with(csrf()).header("Authorization", bearer).contentType("application/json"))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(httpStatus, result.getResponse().getStatus(), body);
        assertEquals(code, objectMapper.readTree(body).path("code").asInt(), body);
    }

    private static JsonNode row(JsonNode list, String periodId) {
        for (JsonNode n : list.path("periods")) {
            if (periodId.equals(n.path("id").asString())) {
                return n;
            }
        }
        throw new AssertionError("period " + periodId + " not in the list: " + list);
    }

    private static List<String> ids(JsonNode array, String field) {
        List<String> out = new java.util.ArrayList<>();
        for (JsonNode n : array) {
            out.add(n.path(field).asString());
        }
        return out;
    }

    private static List<Integer> ints(JsonNode array, String field) {
        List<Integer> out = new java.util.ArrayList<>();
        for (JsonNode n : array) {
            out.add(n.path(field).asInt());
        }
        return out;
    }
}
