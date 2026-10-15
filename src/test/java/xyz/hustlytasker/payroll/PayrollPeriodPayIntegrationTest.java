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
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.5, §5) — the money routes of a period on a real Postgres (V83), end to end
 * through MockMvc: Record payment in a LOCKED and in a CLOSED period (Q1=B, Q4=B), a removed member paid from the snapshot
 * (H2), base override with/without a reason (1607), Revert keeping the row and paying again (Q5=A), the Salary page
 * (snapshot vs live, breakdown by Brand › Project › Sub-folder, tasks without a period), "Changes after lock" after a task
 * is edited post-Close (Q2=A), one adjustment per source item (H4), "My pay" own figures only, the IDOR shape of the new
 * routes, and the old cycle routes gone (404).
 *
 * <p>The LOCKED/CLOSED state is built straight in the tables (snapshot rows, bonus rows) — this class measures the money side;
 * Lock itself is {@code PayrollPeriodController}'s.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollPeriodPayIntegrationTest {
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
        // The built-in rate table: deterministic, and no call to the public rate feeds from a test.
        registry.add("app.fx.live", () -> "false");
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JwtUtil jwtUtil;
    @Autowired JdbcTemplate jdbcTemplate;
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
    @Autowired xyz.hustlytasker.payroll.repository.BonusTierRepository bonusTierRepository;
    @Autowired MonthlyBonusRepository monthlyBonusRepository;
    @Autowired PayoutCurrencyRepository payoutCurrencyRepository;

    // ======================================================================================================= payments

    /** Q1=B: the base is the server's (Σ TASK + ADJUSTMENT rows), the bonus the Lock's; same again = the stored row. */
    @Test
    void recordPayment_inALockedPeriod_serverComputesEverything_retryIsIdempotent_otherFiguresAre1594() throws Exception {
        Agency a = agency("pay_locked");
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.LOCKED);
        snapshotTask(a, october, a.editor(), "1000000");
        snapshotTask(a, october, a.editor(), "500000");
        adjustmentRow(a, october, a.editor(), "-100000", null);
        bonus(a, october, a.editor(), "140000");

        JsonNode paid = data(pay(a, october, a.editor().getId(), null, null), 200);

        assertEquals("PAID", paid.get("status").asString());
        assertAmount("1400000", paid.get("computedBase"));
        assertAmount("1400000", paid.get("baseSalary"));
        assertAmount("140000", paid.get("bonus"));
        assertAmount("1540000", paid.get("totalAmount"));
        assertEquals("VND", paid.get("payoutCurrency").asString());
        assertAmount("1540000", paid.get("payoutAmount"));
        assertEquals(october.getId(), paid.get("payrollPeriodId").asString());
        assertEquals("October 2026", paid.get("periodName").asString());

        JsonNode retry = data(pay(a, october, a.editor().getId(), null, null), 200);
        assertEquals(paid.get("id").asString(), retry.get("id").asString());
        assertEquals(1, rows(october, a.editor()));
        assertEquals(1, audits(a, "payroll.payment_confirmed"));

        assertCode(pay(a, october, a.editor().getId(), "1000000", "half paid in cash"), 400, 1594);
        assertEquals(1, rows(october, a.editor()));
    }

    /** Plan §2.1 / §10.2: Close does not stop late payments — they are read from the snapshot, so the figures do not move. */
    @Test
    void recordPayment_inAClosedPeriod_isALatePaymentFromTheSnapshot() throws Exception {
        Agency a = agency("pay_closed");
        PayrollPeriod september = period(a, "September 2026", PayrollPeriodStatus.CLOSED);
        Task task = snapshotTask(a, september, a.editor(), "800000");
        // The task changed after Close (Q2=A): the payment still pays the snapshot.
        jdbcTemplate.update("UPDATE \"Task\" SET value = 999999 WHERE id = ?", task.getId());

        JsonNode paid = data(pay(a, september, a.editor().getId(), null, null), 200);

        assertAmount("800000", paid.get("totalAmount"));
    }

    @Test
    void recordPayment_inAnOpenPeriod_is1355() throws Exception {
        Agency a = agency("pay_open");
        PayrollPeriod open = period(a, "November 2026", PayrollPeriodStatus.OPEN);
        task(a, open, a.editor(), TaskStatusCatalog.COMPLETED, "100000");

        assertCode(pay(a, open, a.editor().getId(), null, null), 400, 1355);
    }

    /** H2: an editor removed from the workspace after the Lock is still paid what the snapshot owes them. */
    @Test
    void recordPayment_aRemovedMemberIsPaidFromTheSnapshot_aStrangerIsNot() throws Exception {
        Agency a = agency("pay_removed");
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.LOCKED);
        snapshotTask(a, october, a.editor(), "600000");
        workspaceMemberRepository.findByUserIdAndWorkspaceId(a.editor().getId(), a.ws().getId())
                .ifPresent(workspaceMemberRepository::delete);
        User stranger = user("pay_stranger");

        JsonNode paid = data(pay(a, october, a.editor().getId(), null, null), 200);
        assertAmount("600000", paid.get("totalAmount"));

        assertCode(pay(a, october, stranger.getId(), "100", "gift"), 400, 1199);
        assertEquals(0, rows(october, stranger));
    }

    /** Q1=B: overriding the base needs a reason (1607); with one, both figures and the reason are kept. */
    @Test
    void recordPayment_override_withoutReasonIs1607_withReasonKeepsBothFigures() throws Exception {
        Agency a = agency("pay_override");
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.LOCKED);
        snapshotTask(a, october, a.editor(), "1000000");

        assertCode(pay(a, october, a.editor().getId(), "900000", null), 400, 1607);
        assertCode(pay(a, october, a.editor().getId(), "900000", "   "), 400, 1607);
        assertEquals(0, rows(october, a.editor()));
        assertCode(pay(a, october, a.editor().getId(), "-1", "negative"), 400, 400);

        JsonNode paid = data(pay(a, october, a.editor().getId(), "900000", "one cut redone for free"), 200);
        assertAmount("1000000", paid.get("computedBase"));
        assertAmount("900000", paid.get("baseSalary"));
        assertEquals("one cut redone for free", paid.get("baseOverrideReason").asString());
        Payroll row = payrollRepository.findById(paid.get("id").asString()).orElseThrow();
        assertEquals(0, new BigDecimal("1000000").compareTo(row.getComputedBase()));
        assertEquals("one cut redone for free", row.getBaseOverrideReason());
    }

    /** Q4=B: a member paid in USD gets the dong total at today's rate; the rate is stored with the payment. */
    @Test
    void recordPayment_foreignCurrency_isTheDongTotalAtTheRateOfTheDay() throws Exception {
        Agency a = agency("pay_usd");
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.LOCKED);
        snapshotTask(a, october, a.editor(), "2630000");
        payoutCurrencyRepository.save(PayoutCurrency.builder().workspaceId(a.ws().getId()).userId(a.editor().getId())
                .currency("USD").build());

        JsonNode paid = data(pay(a, october, a.editor().getId(), null, null), 200);

        assertEquals("USD", paid.get("payoutCurrency").asString());
        BigDecimal rate = paid.get("payoutRate").decimalValue();
        assertTrue(rate.signum() > 0);
        BigDecimal expected = new BigDecimal("2630000").divide(rate, 10, java.math.RoundingMode.HALF_UP)
                .setScale(2, java.math.RoundingMode.HALF_UP);
        assertAmount(expected.toPlainString(), paid.get("payoutAmount"));
        assertAmount("2630000", paid.get("totalAmount"));
    }

    /** Q5=A: Revert keeps the row (REVERTED, who, when, why); paying again writes a new PAID row beside it. */
    @Test
    void revert_keepsTheRow_thenPayingAgainWritesANewRow() throws Exception {
        Agency a = agency("pay_revert");
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.LOCKED);
        snapshotTask(a, october, a.editor(), "500000");
        String firstId = data(pay(a, october, a.editor().getId(), null, null), 200).get("id").asString();

        JsonNode reverted = data(revert(a, october, a.editor().getId(), "paid to the wrong account"), 200);
        assertEquals("REVERTED", reverted.get("status").asString());
        assertEquals(firstId, reverted.get("id").asString());
        assertEquals("paid to the wrong account", reverted.get("revertReason").asString());
        assertEquals(a.admin().getId(), reverted.get("revertedById").asString());
        assertNotNull(reverted.get("revertedAt"));
        assertCode(revert(a, october, a.editor().getId(), "again"), 400, 1201);
        assertCode(revertWithoutBody(a, october, a.editor().getId()), 400, 400);

        JsonNode again = data(pay(a, october, a.editor().getId(), "450000", "net of the bank fee"), 200);
        assertFalse(firstId.equals(again.get("id").asString()));
        assertEquals(2, rows(october, a.editor()));
        Payroll first = payrollRepository.findById(firstId).orElseThrow();
        assertEquals(Payroll.STATUS_REVERTED, first.getStatus());
        assertNotNull(first.getPaidAt(), "the reverted row keeps its payment stamp");
        assertEquals(1, audits(a, "payroll.payment_reverted"));
        assertEquals(2, audits(a, "payroll.payment_confirmed"));

        // The Salary page shows the PAID row and the trail.
        JsonNode row = editorRow(data(detail(a, october), 200), a.editor().getId());
        assertEquals("PAID", row.get("paymentStatus").asString());
        assertEquals(again.get("id").asString(), row.get("payment").get("id").asString());
        assertEquals(2, row.get("payments").size());

        // A revert in a CLOSED period is allowed (a wrong late payment stays correctable).
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET status = 'CLOSED', \"closedAt\" = now() WHERE id = ?", october.getId());
        assertEquals("REVERTED", data(revert(a, october, a.editor().getId(), "late fix"), 200).get("status").asString());
    }

    // ====================================================================================================== Salary page

    @Test
    void salaryPage_lockedPeriod_readsTheSnapshot_recipientsAreItsPeople_withTheBreakdown() throws Exception {
        Agency a = agency("page_locked");
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.LOCKED);
        snapshotTask(a, october, a.editor(), "1000000", "Ronda", "Tháng 10", "Edit");
        snapshotTask(a, october, a.editor(), "500000", "Ronda", "Tháng 10", "Edit");
        snapshotTask(a, october, a.editor(), "250000", "Leo Nieto", null, null);
        User removed = user("page_removed");
        snapshotTask(a, october, removed, "300000", "Ronda", null, null);
        bonus(a, october, a.editor(), "175000");
        Task orphan = task(a, null, a.editor(), TaskStatusCatalog.COMPLETED, "70000");

        JsonNode page = data(detail(a, october), 200);

        assertEquals("SNAPSHOT", page.get("source").asString());
        assertEquals("LOCKED", page.get("period").get("status").asString());
        assertEquals(2, page.get("editors").size(), "the snapshot's two people — not the admin, who is a member with no pay");
        JsonNode ed = editorRow(page, a.editor().getId());
        assertAmount("1750000", ed.get("base"));
        assertAmount("175000", ed.get("bonusAmount"));
        assertAmount("1925000", ed.get("total"));
        assertEquals("UNPAID", ed.get("paymentStatus").asString());
        JsonNode first = ed.get("breakdown").get(0);
        assertEquals("Ronda", first.get("brandName").asString());
        assertEquals("Tháng 10", first.get("projectName").asString());
        assertEquals("Edit", first.get("projectFolderName").asString());
        assertEquals(2, first.get("taskCount").asLong());
        assertAmount("1500000", first.get("totalVnd"));
        JsonNode gone = editorRow(page, removed.getId());
        assertFalse(gone.get("member").asBoolean());
        assertTrue(gone.get("unpaidReasons").toString().contains("NOT_A_MEMBER"));
        assertEquals(1, page.get("tasksWithoutPeriodCount").asLong());
        assertEquals(orphan.getId(), page.get("tasksWithoutPeriod").get(0).get("id").asString());
        assertTrue(page.get("tasksWithoutPeriod").get(0).get("completed").asBoolean());
    }

    /** OPEN: live from the period's tasks, with real Brand › Project › Sub-folder names; other periods do not count. */
    @Test
    void salaryPage_openPeriod_isLive_andOnlyThatPeriodsTasksCount() throws Exception {
        Agency a = agency("page_open");
        PayrollPeriod november = period(a, "November 2026", PayrollPeriodStatus.OPEN);
        PayrollPeriod december = period(a, "December 2026", PayrollPeriodStatus.OPEN);
        Client brand = client(a, "Ronda", null);
        Client project = client(a, "Launch", brand.getId());
        ProjectFolder folder = projectFolderRepository.save(ProjectFolder.builder().workspaceId(a.ws().getId())
                .clientId(project.getId()).name("Edit").build());
        Task done = task(a, november, a.editor(), TaskStatusCatalog.COMPLETED, "400000");
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientId\" = ?, \"projectFolderId\" = ? WHERE id = ?",
                project.getId(), folder.getId(), done.getId());
        task(a, november, a.editor(), TaskStatusCatalog.IN_PROGRESS, "250000");
        task(a, november, a.editor(), TaskStatusCatalog.OVERDUE, "90000");
        task(a, december, a.editor(), TaskStatusCatalog.COMPLETED, "9000000");

        JsonNode page = data(detail(a, november), 200);

        assertEquals("LIVE", page.get("source").asString());
        JsonNode ed = editorRow(page, a.editor().getId());
        assertAmount("400000", ed.get("completedRevenue"));
        assertAmount("250000", ed.get("pendingRevenue"));
        assertEquals(1, ed.get("overdueExcludedCount").asLong());
        assertEquals("[\"PERIOD_OPEN\"]", ed.get("unpaidReasons").toString());
        JsonNode group = ed.get("breakdown").get(0);
        assertEquals(brand.getName(), group.get("brandName").asString()); // the fixture suffixes client names
        assertEquals(project.getName(), group.get("projectName").asString());
        assertEquals("Edit", group.get("projectFolderName").asString());
        assertEquals(2, page.get("unfinishedTaskCount").asLong());
        assertNotNull(editorRow(page, a.admin().getId()), "an OPEN period lists every member");
    }

    // ========================================================================================= changes after lock / adjustments

    /** Q2=A + H4: a task edited after Close shows up as a change; it is made up for once, in an OPEN period. */
    @Test
    void discrepancies_afterEditingTasksPostClose_thenOneAdjustmentPerSourceItem() throws Exception {
        Agency a = agency("disc");
        PayrollPeriod september = period(a, "September 2026", PayrollPeriodStatus.CLOSED);
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        User other = user("disc_other");
        member(a.ws(), other, WorkspaceRole.MEMBER);
        Task raised = snapshotTask(a, september, a.editor(), "500000");
        Task reopened = snapshotTask(a, september, a.editor(), "300000");
        Task reassigned = snapshotTask(a, september, a.editor(), "200000");
        Task deleted = snapshotTask(a, september, a.editor(), "100000");
        Task untouched = snapshotTask(a, september, a.editor(), "50000");
        jdbcTemplate.update("UPDATE \"Task\" SET value = 650000 WHERE id = ?", raised.getId());
        jdbcTemplate.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.REVISION, reopened.getId());
        jdbcTemplate.update("UPDATE \"Task\" SET \"assigneeId\" = ? WHERE id = ?", other.getId(), reassigned.getId());
        jdbcTemplate.update("DELETE FROM \"Task\" WHERE id = ?", deleted.getId());

        JsonNode found = data(discrepancies(a, september), 200);

        assertEquals(4, found.get("count").asInt());
        Map<String, JsonNode> byTask = new HashMap<>();
        found.get("discrepancies").forEach(d -> byTask.put(d.get("taskId").asString(), d));
        assertFalse(byTask.containsKey(untouched.getId()));
        assertEquals("[\"VALUE_CHANGED\"]", byTask.get(raised.getId()).get("kinds").toString());
        assertAmount("650000", byTask.get(raised.getId()).get("liveValue"));
        assertAmount("150000", byTask.get(raised.getId()).get("deltaVnd"));
        assertEquals("[\"NOT_COMPLETED\"]", byTask.get(reopened.getId()).get("kinds").toString());
        assertEquals("[\"ASSIGNEE_CHANGED\"]", byTask.get(reassigned.getId()).get("kinds").toString());
        assertEquals(other.getId(), byTask.get(reassigned.getId()).get("liveAssigneeId").asString());
        assertEquals("[\"TASK_DELETED\"]", byTask.get(deleted.getId()).get("kinds").toString());
        assertFalse(byTask.get(deleted.getId()).get("taskExists").asBoolean());
        assertEquals(4, data(detail(a, september), 200).get("discrepancyCount").asInt());

        // Make up for the raised value once, in the OPEN period.
        String sourceItemId = byTask.get(raised.getId()).get("itemId").asString();
        JsonNode adj = data(adjust(a, october, a.editor().getId(), "150000", "value raised after close", sourceItemId), 200);
        assertEquals("ADJUSTMENT", adj.get("kind").asString());
        assertEquals(sourceItemId, adj.get("sourceItemId").asString());
        // The same again is a retry; a second, different make-up is refused (no double compensation).
        assertEquals(adj.get("id").asString(),
                data(adjust(a, october, a.editor().getId(), "150000", "value raised after close", sourceItemId), 200)
                        .get("id").asString());
        assertCode(adjust(a, october, a.editor().getId(), "150001", "again", sourceItemId), 400, 1594);
        // Not into a LOCKED/CLOSED period, not zero.
        assertCode(adjust(a, september, a.editor().getId(), "1", "x", null), 400, 1604);
        assertCode(adjust(a, october, a.editor().getId(), "0", "x", null), 400, 1200);
        assertEquals(1, payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(a.ws().getId(), october.getId(),
                PayrollPeriodItemKind.ADJUSTMENT).size());

        // The list now shows it as made up.
        JsonNode again = data(discrepancies(a, september), 200);
        again.get("discrepancies").forEach(d -> {
            if (sourceItemId.equals(d.get("itemId").asString())) {
                assertEquals(adj.get("id").asString(), d.get("adjustment").get("id").asString());
                assertEquals("October 2026", d.get("adjustment").get("periodName").asString());
            }
        });

        // The adjustment is part of October's computed base once October is locked and paid.
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET status = 'LOCKED', \"lockedAt\" = now() WHERE id = ?", october.getId());
        snapshotTask(a, october, a.editor(), "100000");
        assertAmount("250000", data(pay(a, october, a.editor().getId(), null, null), 200).get("computedBase"));
    }

    @Test
    void adjustment_deleteWhileOpen_thenTheSourceCanBeMadeUpForAgain() throws Exception {
        Agency a = agency("adj_delete");
        PayrollPeriod september = period(a, "September 2026", PayrollPeriodStatus.CLOSED);
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        snapshotTask(a, september, a.editor(), "100000");
        String sourceItemId = payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(a.ws().getId(),
                september.getId(), PayrollPeriodItemKind.TASK).get(0).getId();
        String first = data(adjust(a, october, a.editor().getId(), "5000", "typo", sourceItemId), 200).get("id").asString();

        assertEquals(200, mockMvc.perform(withAdmin(delete(base(a, october) + "/adjustments/" + first), a)).andReturn()
                .getResponse().getStatus());
        assertCode(mockMvc.perform(withAdmin(delete(base(a, october) + "/adjustments/" + first), a)).andReturn(), 404, 404);

        assertEquals(200, adjust(a, october, a.editor().getId(), "50000", "right amount", sourceItemId).getResponse().getStatus());
        assertEquals(1, audits(a, "payroll.adjustment_deleted"));
    }

    /**
     * The whole money cycle through the real routes (with ka-period's period routes): create two periods, tasks, Lock
     * ("Calculate bonuses") snapshots the Completed one, the Salary page reads the snapshot, Record payment, Close moving the
     * unfinished task to the open period, a late change shows as a discrepancy, and it is made up for in the open period.
     */
    @Test
    void endToEnd_lockPayCloseThenMakeUp_throughThePeriodRoutes() throws Exception {
        Agency a = agency("e2e");
        String periods = "/api/v1/workspaces/" + a.ws().getId() + "/payroll/periods";
        String octoberId = data(mockMvc.perform(withAdmin(post(periods), a).contentType("application/json")
                .content(json(Map.of("name", "October 2026")))).andReturn(), 200).get("id").asString();
        Thread.sleep(5);
        String novemberId = data(mockMvc.perform(withAdmin(post(periods), a).contentType("application/json")
                .content(json(Map.of("name", "November 2026")))).andReturn(), 200).get("id").asString();
        PayrollPeriod october = payrollPeriodRepository.findById(octoberId).orElseThrow();
        PayrollPeriod november = payrollPeriodRepository.findById(novemberId).orElseThrow();
        Task done = task(a, october, a.editor(), TaskStatusCatalog.COMPLETED, "1200000");
        Task running = task(a, october, a.editor(), TaskStatusCatalog.IN_PROGRESS, "300000");

        MvcResult lock = mockMvc.perform(withAdmin(post(base(a, october) + "/bonus"), a)).andReturn();
        assertEquals(200, lock.getResponse().getStatus(), lock.getResponse().getContentAsString());

        JsonNode page = data(detail(a, october), 200);
        assertEquals("SNAPSHOT", page.get("source").asString());
        JsonNode ed = editorRow(page, a.editor().getId());
        assertAmount("1200000", ed.get("base"));
        assertEquals(1, ed.get("taskCount").asLong());
        assertAmount("300000", ed.get("pendingRevenue"));

        JsonNode paid = data(pay(a, october, a.editor().getId(), null, null), 200);
        assertAmount("1200000", paid.get("computedBase"));

        MvcResult close = mockMvc.perform(withAdmin(post(base(a, october) + "/close"), a).contentType("application/json")
                .content(json(Map.of("reviewed", true, "moveUnfinishedTo", novemberId)))).andReturn();
        assertEquals(200, close.getResponse().getStatus(), close.getResponse().getContentAsString());
        assertEquals(novemberId, taskRepository.findById(running.getId()).orElseThrow().getPayrollPeriodId());

        // After Close: the task's pay is raised (Q2=A — the closed period keeps paying its snapshot).
        jdbcTemplate.update("UPDATE \"Task\" SET value = 1500000 WHERE id = ?", done.getId());
        JsonNode found = data(discrepancies(a, october), 200);
        assertEquals(1, found.get("count").asInt());
        JsonNode change = found.get("discrepancies").get(0);
        assertEquals("[\"VALUE_CHANGED\"]", change.get("kinds").toString());
        assertAmount("300000", change.get("deltaVnd"));
        assertAmount("1200000", editorRow(data(detail(a, october), 200), a.editor().getId()).get("payment").get("totalAmount"));

        data(adjust(a, november, a.editor().getId(), "300000", "raise agreed after close", change.get("itemId").asString()), 200);
        JsonNode nov = editorRow(data(detail(a, november), 200), a.editor().getId());
        assertAmount("300000", nov.get("adjustmentTotal"));
        assertAmount("300000", nov.get("pendingRevenue")); // the unfinished task Close moved in
        assertAmount("300000", nov.get("base"));
    }

    // ================================================================================= round A2 (owner Q3 + Q6, 2026-10-12)

    /**
     * Penalty points are gone: the summary rows a Lock writes hold the pay only (round E's V86 dropped the totalPenalty /
     * errorRate / rank columns), a member with only a cancelled task gets no row and no line, the Lock and Salary page responses
     * carry no penalty or rank field, and the payment total is base + bonus. The top-N bonus (pay ranking at Lock) still works.
     */
    @Test
    void lock_writesNoPenaltyOrGrade_andPaymentTotalIsBasePlusBonus() throws Exception {
        Agency a = agency("a2_lock");
        User penalisedOnly = user("a2_lock_penalised");
        member(a.ws(), penalisedOnly, WorkspaceRole.MEMBER);
        bonusTierRepository.save(xyz.hustlytasker.payroll.entity.BonusTier.builder().profileId(a.profile().getId()).rank(1)
                .enabled(true).percent(BigDecimal.TEN).build());
        PayrollPeriod october = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        task(a, october, a.editor(), TaskStatusCatalog.COMPLETED, "1000000");
        task(a, october, penalisedOnly, TaskStatusCatalog.CANCELLED, "50000");

        // OPEN: the live page lists every member, without penalty or rank fields.
        JsonNode open = data(detail(a, october), 200);
        for (JsonNode row : open.get("editors")) {
            assertFalse(row.has("totalPenalty") || row.has("rank"), row.toString());
        }

        JsonNode lock = data(mockMvc.perform(withAdmin(post(base(a, october) + "/bonus"), a)).andReturn(), 200);
        assertEquals(1, lock.get("editors").size(), "the snapshot's editor only — no penalty-only row: " + lock);
        JsonNode summary = lock.get("editors").get(0);
        assertEquals(a.editor().getId(), summary.get("userId").asString());
        assertFalse(summary.has("totalPenalty"), summary.toString());
        assertAmount("1000000", summary.get("baseVnd"));
        assertEquals(1, summary.get("bonusRank").asInt());
        assertAmount("100000", summary.get("bonusAmount"));

        List<Map<String, Object>> ranks = jdbcTemplate.queryForList("SELECT \"userId\", \"totalTasks\", \"baseVnd\" "
                + "FROM \"MonthlyRank\" WHERE \"payrollPeriodId\" = ?", october.getId());
        assertEquals(1, ranks.size(), ranks.toString());
        assertEquals(a.editor().getId(), ranks.get(0).get("userId"));
        assertEquals(1, ((Number) ranks.get(0).get("totalTasks")).intValue());
        assertEquals(0, new BigDecimal("1000000").compareTo((BigDecimal) ranks.get(0).get("baseVnd")), ranks.toString());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = "
                + "current_schema() AND table_name = 'MonthlyRank' AND column_name IN ('totalPenalty', 'errorRate', 'rank')",
                Integer.class), "V86: no penalty or grade column left");

        JsonNode page = data(detail(a, october), 200);
        assertEquals(1, page.get("editors").size(), "LOCKED: the snapshot's people only: " + page.get("editors"));
        JsonNode ed = editorRow(page, a.editor().getId());
        assertFalse(ed.has("totalPenalty") || ed.has("rank"), ed.toString());
        assertAmount("1000000", ed.get("base"));
        assertAmount("100000", ed.get("bonusAmount"));
        assertAmount("1100000", ed.get("total"));

        JsonNode paid = data(pay(a, october, a.editor().getId(), null, null), 200);
        assertAmount("1000000", paid.get("baseSalary"));
        assertAmount("100000", paid.get("bonus"));
        assertAmount("1100000", paid.get("totalAmount"));
    }

    /**
     * A legacy LOCKED period (migrated) keeps its old MonthlyRank rows — among them a summary-only editor with no work in the
     * snapshot — and a legacy PAID row. The Salary page lists no summary-only person, and reading it leaves the paid row and the
     * legacy rank rows exactly as they were (historic paid figures never change). Round E: the penalty and grade columns are gone
     * (V86); the rest of the row stays.
     */
    @Test
    void salaryPage_legacyRankRows_areNotShown_andTheLegacyPaidRowIsUnchanged() throws Exception {
        Agency a = agency("a2_legacy");
        User penalisedOnly = user("a2_legacy_rankonly");
        member(a.ws(), penalisedOnly, WorkspaceRole.MEMBER);
        PayrollPeriod september = period(a, "September 2026", PayrollPeriodStatus.LOCKED);
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET \"legacyMonth\" = 9, \"legacyYear\" = 2026 WHERE id = ?", september.getId());
        snapshotTask(a, september, a.editor(), "500000");
        for (Object[] rank : new Object[][]{{a.editor().getId(), 1, "500000"}, {penalisedOnly.getId(), 0, "0"}}) {
            jdbcTemplate.update("INSERT INTO \"MonthlyRank\" (id, \"userId\", \"workspaceId\", \"payrollPeriodId\", month, year, "
                            + "\"totalTasks\", \"baseVnd\", \"updatedAt\") VALUES (?, ?, ?, ?, 9, 2026, ?, ?, CURRENT_TIMESTAMP)",
                    UUID.randomUUID().toString(), rank[0], a.ws().getId(), september.getId(), rank[1],
                    new BigDecimal((String) rank[2]));
        }
        Payroll legacyPaid = payrollRepository.save(Payroll.builder().userId(a.editor().getId()).workspaceId(a.ws().getId())
                .payrollPeriodId(september.getId()).month(9).year(2026).baseSalary(new BigDecimal("480000"))
                .bonus(new BigDecimal("20000")).totalAmount(new BigDecimal("450000")).status(Payroll.STATUS_PAID)
                .paidAt(LocalDateTime.of(2026, 10, 2, 9, 0)).build());
        String rowSql = "SELECT \"baseSalary\", bonus, \"totalAmount\", status, \"paidAt\", \"computedBase\", month, year, "
                + "\"payoutCurrency\", \"payoutAmount\", \"payoutRate\" FROM \"Payroll\" WHERE id = ?";
        String rankSql = "SELECT \"userId\", \"totalTasks\", \"baseVnd\" FROM \"MonthlyRank\" WHERE \"payrollPeriodId\" = ? "
                + "ORDER BY \"userId\"";
        Map<String, Object> paidBefore = jdbcTemplate.queryForMap(rowSql, legacyPaid.getId());
        List<Map<String, Object>> ranksBefore = jdbcTemplate.queryForList(rankSql, september.getId());

        JsonNode page = data(detail(a, september), 200);

        assertEquals(1, page.get("editors").size(), "no summary-only person: " + page.get("editors"));
        JsonNode ed = editorRow(page, a.editor().getId());
        assertFalse(ed.has("totalPenalty") || ed.has("rank"), ed.toString());
        assertEquals("PAID", ed.get("paymentStatus").asString());
        assertAmount("450000", ed.get("payment").get("totalAmount"));
        assertAmount("480000", ed.get("payment").get("baseSalary"));
        assertAmount("20000", ed.get("legacyPaidBaseDelta"));
        assertTrue(ed.get("unpaidReasons").isEmpty(), ed.get("unpaidReasons").toString());

        assertEquals(paidBefore, jdbcTemplate.queryForMap(rowSql, legacyPaid.getId()), "the legacy PAID row never changes");
        assertEquals(ranksBefore, jdbcTemplate.queryForList(rankSql, september.getId()), "legacy rank rows are kept as they are");
    }

    // =========================================================================================================== my pay

    @Test
    void myPay_ownFiguresOnly_historyCarriesPeriodAndRevertedRows() throws Exception {
        Agency a = agency("mypay");
        User editorB = user("mypay_b");
        member(a.ws(), editorB, WorkspaceRole.MEMBER);
        PayrollPeriod september = period(a, "September 2026", PayrollPeriodStatus.LOCKED);
        snapshotTask(a, september, a.editor(), "300000");
        data(pay(a, september, a.editor().getId(), null, null), 200);
        data(revert(a, september, a.editor().getId(), "wrong"), 200);
        data(pay(a, september, a.editor().getId(), null, null), 200);
        PayrollPeriod november = period(a, "November 2026", PayrollPeriodStatus.OPEN);
        task(a, november, a.editor(), TaskStatusCatalog.IN_PROGRESS, "1000000");
        task(a, november, a.editor(), TaskStatusCatalog.OVERDUE, "300000");
        task(a, november, a.editor(), TaskStatusCatalog.COMPLETED, "2000000");
        task(a, november, editorB, TaskStatusCatalog.COMPLETED, "9000000");

        // Default period: the newest OPEN one.
        JsonNode mine = data(mockMvc.perform(get("/api/v1/workspaces/" + a.ws().getId() + "/payroll/me/pending")
                .header("Authorization", bearer(a.editor()))).andReturn(), 200);
        assertEquals(november.getId(), mine.get("payrollPeriodId").asString());
        assertEquals(a.editor().getId(), mine.get("userId").asString());
        assertAmount("1000000", mine.get("pendingRevenue"));
        assertEquals(1, mine.get("overdueExcludedCount").asLong());
        assertAmount("2000000", mine.get("approvedRevenue"));
        assertFalse(mine.toString().contains(editorB.getId()) || mine.toString().contains("9000000"), mine.toString());

        // A paid period: nothing approved-not-paid any more.
        JsonNode sept = data(mockMvc.perform(get("/api/v1/workspaces/" + a.ws().getId() + "/payroll/me/pending")
                .param("periodId", september.getId()).header("Authorization", bearer(a.editor()))).andReturn(), 200);
        assertTrue(sept.get("paid").asBoolean());
        assertAmount("0", sept.get("approvedRevenue"));

        // History: own rows only, with the period, REVERTED included.
        JsonNode history = data(mockMvc.perform(get("/api/v1/users/me/payroll")
                .header("Authorization", bearer(a.editor()))).andReturn(), 200);
        assertEquals(2, history.size());
        List<String> statuses = new ArrayList<>();
        history.forEach(row -> {
            statuses.add(row.get("status").asString());
            assertEquals("September 2026", row.get("periodName").asString());
            assertEquals(a.ws().getId(), row.get("workspaceId").asString());
        });
        assertEquals(List.of("PAID", "REVERTED"), statuses);
        assertEquals(0, data(mockMvc.perform(get("/api/v1/users/me/payroll")
                .header("Authorization", bearer(editorB))).andReturn(), 200).size());

        // The admin page stays closed to an editor; another workspace's period id is 1603; a stranger gets 1103.
        assertCode(mockMvc.perform(get(base(a, november)).header("Authorization", bearer(a.editor()))).andReturn(), 403, 1103);
        Agency other = agency("mypay_other");
        PayrollPeriod foreign = period(other, "Foreign", PayrollPeriodStatus.OPEN);
        assertCode(mockMvc.perform(get("/api/v1/workspaces/" + a.ws().getId() + "/payroll/me/pending")
                .param("periodId", foreign.getId()).header("Authorization", bearer(a.editor()))).andReturn(), 404, 1603);
        assertCode(mockMvc.perform(get("/api/v1/workspaces/" + a.ws().getId() + "/payroll/me/pending")
                .header("Authorization", bearer(user("mypay_stranger")))).andReturn(), 403, 1103);
    }

    // ============================================================================================== guards and old routes

    /** IDOR: a stranger gets byte-identical 1103 for a real foreign workspace and a random id; a foreign period is 1603. */
    @Test
    void newRoutes_strangerGetsTheGenericDenial_andAForeignPeriodIs1603() throws Exception {
        Agency victim = agency("idor_victim");
        PayrollPeriod period = period(victim, "October 2026", PayrollPeriodStatus.LOCKED);
        User intruder = user("idor_intruder");
        String random = UUID.randomUUID().toString();
        String payBody = json(Map.of("userId", victim.editor().getId()));
        String revertBody = json(Map.of("reason", "x"));
        String adjustBody = json(Map.of("userId", victim.editor().getId(), "amountVnd", 1, "reason", "x"));
        for (String[] route : new String[][]{
                {"GET", ""}, {"POST", "/payments"}, {"DELETE", "/payments/" + victim.editor().getId()},
                {"GET", "/discrepancies"}, {"POST", "/adjustments"}, {"DELETE", "/adjustments/" + random}}) {
            String body = route[1].startsWith("/payments/") ? revertBody : route[1].equals("/payments") ? payBody
                    : route[1].equals("/adjustments") ? adjustBody : null;
            String foreign = mockMvc.perform(request(route[0], "/api/v1/workspaces/" + victim.ws().getId() + "/payroll/periods/"
                    + period.getId() + route[1], body, intruder)).andReturn().getResponse().getContentAsString();
            String randomWs = mockMvc.perform(request(route[0], "/api/v1/workspaces/" + random + "/payroll/periods/"
                    + period.getId() + route[1], body, intruder)).andReturn().getResponse().getContentAsString();
            assertTrue(foreign.contains("\"code\":1103"), route[0] + route[1] + ": " + foreign);
            assertEquals(foreign, randomWs, route[0] + route[1]);
        }

        Agency attacker = agency("idor_attacker");
        assertCode(mockMvc.perform(get("/api/v1/workspaces/" + attacker.ws().getId() + "/payroll/periods/" + period.getId())
                .header("Authorization", bearer(attacker.admin()))).andReturn(), 404, 1603);
        assertCode(mockMvc.perform(request("POST", "/api/v1/workspaces/" + attacker.ws().getId() + "/payroll/periods/"
                + period.getId() + "/payments", payBody, attacker.admin())).andReturn(), 404, 1603);
    }

    /** Plan §4.5: the cycle routes are gone — an old web build gets a plain 404, not a 500. */
    @Test
    void oldCycleRoutesAreGone() throws Exception {
        Agency a = agency("old_routes");
        String ws = "/api/v1/workspaces/" + a.ws().getId() + "/payroll";
        String payBody = json(Map.of("userId", a.editor().getId(), "baseSalary", 1, "bonus", 0, "totalAmount", 1));
        assertCode(mockMvc.perform(request("GET", ws, null, a.admin())).andReturn(), 404, 404);
        assertCode(mockMvc.perform(request("GET", ws + "/lock", null, a.admin())).andReturn(), 404, 404);
        assertCode(mockMvc.perform(request("POST", ws + "/bonus", null, a.admin())).andReturn(), 404, 404);
        assertCode(mockMvc.perform(request("DELETE", ws + "/bonus", null, a.admin())).andReturn(), 404, 404);
        assertCode(mockMvc.perform(request("POST", ws + "/payments", payBody, a.admin())).andReturn(), 404, 404);
        assertCode(mockMvc.perform(request("DELETE", ws + "/payments/" + a.editor().getId(), null, a.admin())).andReturn(),
                404, 404);
    }

    // ========================================================================================================= fixtures

    private record Agency(Profile profile, Workspace ws, User admin, User editor) {
    }

    private Agency agency(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = user(tag + "_admin");
        member(ws, admin, WorkspaceRole.ADMIN);
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        User editor = user(tag + "_editor");
        member(ws, editor, WorkspaceRole.MEMBER);
        return new Agency(profile, ws, admin, editor);
    }

    private User user(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").role(UserRole.USER)
                .sessionVersion(0).emailVerified(true).build());
    }

    private void member(Workspace ws, User user, WorkspaceRole role) {
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build()));
    }

    private PayrollPeriod period(Agency a, String name, PayrollPeriodStatus status) {
        LocalDateTime now = LocalDateTime.now();
        return payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(a.ws().getId()).profileId(a.profile().getId())
                .name(name).status(status)
                .lockedAt(status.isLockedOrClosed() ? now : null)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null)
                .build());
    }

    private Task task(Agency a, PayrollPeriod period, User assignee, String status, String value) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(a.ws().getId())
                .profileId(a.profile().getId()).payrollPeriodId(period != null ? period.getId() : null)
                .assigneeId(assignee.getId()).status(status).value(new BigDecimal(value)).wageVND(new BigDecimal(value))
                .isArchived(false).version(0).build());
    }

    /** A Completed task of {@code period} and its snapshot row, as the Lock would have written it. */
    private Task snapshotTask(Agency a, PayrollPeriod period, User assignee, String value) {
        return snapshotTask(a, period, assignee, value, null, null, null);
    }

    private Task snapshotTask(Agency a, PayrollPeriod period, User assignee, String value, String brand, String project,
                              String folder) {
        Task task = task(a, period, assignee, TaskStatusCatalog.COMPLETED, value);
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId()).workspaceId(a.ws().getId())
                .kind(PayrollPeriodItemKind.TASK).taskId(task.getId()).assigneeId(assignee.getId())
                .valueVnd(new BigDecimal(value)).title(task.getTitle()).brandName(brand).projectName(project)
                .clientName(project != null ? project : brand).projectFolderName(folder)
                .completedAt(LocalDateTime.now()).build());
        return task;
    }

    private void adjustmentRow(Agency a, PayrollPeriod period, User assignee, String value, String sourceItemId) {
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId()).workspaceId(a.ws().getId())
                .kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(assignee.getId()).valueVnd(new BigDecimal(value))
                .reason("made while OPEN").sourceItemId(sourceItemId).build());
    }

    private void bonus(Agency a, PayrollPeriod period, User user, String amount) {
        monthlyBonusRepository.save(MonthlyBonus.builder().userId(user.getId()).workspaceId(a.ws().getId())
                .profileId(a.profile().getId()).payrollPeriodId(period.getId()).rank(1).revenue(BigDecimal.ONE)
                .bonusPercent(BigDecimal.TEN).bonusAmount(new BigDecimal(amount)).executionTimeHours(0d)
                .calculatedAt(LocalDateTime.now()).build());
    }

    private Client client(Agency a, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID().toString().substring(0, 4))
                .profileId(a.profile().getId()).status("ACTIVE").parentId(parentId).tier(ClientTier.standard).inputQuality(3)
                .paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    // ============================================================================================================ http

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private static String base(Agency a, PayrollPeriod period) {
        return "/api/v1/workspaces/" + a.ws().getId() + "/payroll/periods/" + period.getId();
    }

    private MockHttpServletRequestBuilder withAdmin(MockHttpServletRequestBuilder builder, Agency a) {
        return builder.with(csrf()).header("Authorization", bearer(a.admin()));
    }

    private MockHttpServletRequestBuilder request(String method, String url, String body, User caller) {
        MockHttpServletRequestBuilder builder = switch (method) {
            case "GET" -> get(url);
            case "POST" -> post(url);
            case "DELETE" -> delete(url);
            default -> throw new IllegalArgumentException(method);
        };
        builder = builder.with(csrf()).header("Authorization", bearer(caller));
        if (body != null) {
            builder = builder.contentType("application/json").content(body);
        }
        return builder;
    }

    private MvcResult pay(Agency a, PayrollPeriod period, String userId, String override, String reason) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("userId", userId);
        if (override != null) {
            body.put("baseOverride", new BigDecimal(override));
        }
        if (reason != null) {
            body.put("overrideReason", reason);
        }
        return mockMvc.perform(withAdmin(post(base(a, period) + "/payments"), a).contentType("application/json")
                .content(json(body))).andReturn();
    }

    private MvcResult revert(Agency a, PayrollPeriod period, String userId, String reason) throws Exception {
        return mockMvc.perform(withAdmin(delete(base(a, period) + "/payments/" + userId), a).contentType("application/json")
                .content(json(Map.of("reason", reason)))).andReturn();
    }

    private MvcResult revertWithoutBody(Agency a, PayrollPeriod period, String userId) throws Exception {
        return mockMvc.perform(withAdmin(delete(base(a, period) + "/payments/" + userId), a)).andReturn();
    }

    private MvcResult adjust(Agency a, PayrollPeriod period, String userId, String amount, String reason, String sourceItemId)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("userId", userId);
        body.put("amountVnd", new BigDecimal(amount));
        body.put("reason", reason);
        if (sourceItemId != null) {
            body.put("sourceItemId", sourceItemId);
        }
        return mockMvc.perform(withAdmin(post(base(a, period) + "/adjustments"), a).contentType("application/json")
                .content(json(body))).andReturn();
    }

    private MvcResult detail(Agency a, PayrollPeriod period) throws Exception {
        return mockMvc.perform(get(base(a, period)).header("Authorization", bearer(a.admin()))).andReturn();
    }

    private MvcResult discrepancies(Agency a, PayrollPeriod period) throws Exception {
        return mockMvc.perform(get(base(a, period) + "/discrepancies").header("Authorization", bearer(a.admin()))).andReturn();
    }

    private String json(Object body) {
        return objectMapper.writeValueAsString(body);
    }

    private JsonNode data(MvcResult result, int expectedStatus) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertEquals(expectedStatus, result.getResponse().getStatus(), content);
        return objectMapper.readTree(content).get("data");
    }

    private static void assertCode(MvcResult result, int status, int code) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertEquals(status, result.getResponse().getStatus(), content);
        assertTrue(content.contains("\"code\":" + code), "expected code " + code + ", got " + content);
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertNotNull(node, "missing amount");
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()), expected + " vs " + node);
    }

    private static JsonNode editorRow(JsonNode page, String userId) {
        for (JsonNode row : page.get("editors")) {
            if (userId.equals(row.get("userId").asString())) {
                return row;
            }
        }
        throw new AssertionError("no editor row for " + userId + " in " + page.get("editors"));
    }

    private int rows(PayrollPeriod period, User user) {
        Integer n = jdbcTemplate.queryForObject("SELECT count(*) FROM \"Payroll\" WHERE \"payrollPeriodId\" = ? AND \"userId\" = ?",
                Integer.class, period.getId(), user.getId());
        return n == null ? 0 : n;
    }

    private int audits(Agency a, String action) {
        Integer n = jdbcTemplate.queryForObject("SELECT count(*) FROM \"AuditLog\" WHERE \"workspaceId\" = ? AND action = ?",
                Integer.class, a.ws().getId(), action);
        return n == null ? 0 : n;
    }
}
