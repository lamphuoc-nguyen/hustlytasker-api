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
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Round E (owner decision 2026-10-14) — the "Monthly rank" of a payroll period on a real Postgres, end to end through the
 * HTTP routes: a Lock of three editors with a two-tier bonus writes one {@code MonthlyRank} row per snapshot editor and the
 * ranking shows them in the Lock's order with the same bonus and total as the Salary page; Revert bonuses empties it; a
 * CLOSED period still reads; an OPEN one says the ranking comes at Lock; legacy rows (old app, month/year) show; and the
 * Salary page's read rule (MEMBER, workspace ADMIN without Profile ADMIN, foreign workspace → 1103; foreign period → 1603).
 * ke-final review: a legacy period the old app never ranked lists its rebuilt snapshot like the Salary page,
 * {@code fromOldApp} tells an old-app period from a legacy period locked by this app.
 *
 * <p>Round E2 (owner answers of 2026-10-14): a locked period with adjustments ranked with the workspace switch "Count
 * adjustments in the Monthly rank" off (the default: task pay, position n = bonus tier n) and on (task pay + adjustments,
 * negative ones too, an adjustment-only editor listed, totals = the Salary page's, the bonuses as given at Lock), back off
 * again; an OPEN period has no rows either way; an old-app period is ordered by money with its stored tiers on their rows;
 * V87 applied on boot.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollRankingIntegrationTest {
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
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired MonthlyRankRepository monthlyRankRepository;
    @Autowired MonthlyBonusRepository monthlyBonusRepository;
    @Autowired PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired JdbcTemplate jdbc;

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void lockOfThreeEditorsWithTwoTiers_rankingMatchesTheSalaryPage_revertEmptiesIt_closedStillReads() throws Exception {
        Tenant t = tenant("rk_lock");
        User anh = editor(t, "ed_anh", "Anh");
        User bao = editor(t, "ed_bao", null);
        User chi = editor(t, "ed_chi", null);
        call(patch("/api/v1/profiles/" + t.profile().getId() + "/bonus-config").content(json(Map.of("tiers", List.of(
                Map.of("rank", 1, "enabled", true, "percent", 10),
                Map.of("rank", 2, "enabled", true, "percent", 5))))), t);
        String october = createPeriod(t, "October 2026");
        PayrollPeriod period = payrollPeriodRepository.findById(october).orElseThrow();
        // Anh and Bao tie on base (1 500 000): Anh has more tasks, so Anh is first — the Lock's own order.
        taskRepository.save(task(t, period, anh, TaskStatusCatalog.COMPLETED, "1000000"));
        taskRepository.save(task(t, period, anh, TaskStatusCatalog.COMPLETED, "500000"));
        taskRepository.save(task(t, period, bao, TaskStatusCatalog.COMPLETED, "1500000"));
        taskRepository.save(task(t, period, chi, TaskStatusCatalog.COMPLETED, "800000"));

        JsonNode open = call(get(ranking(t, october)), t);
        assertFalse(open.path("rankingAvailable").asBoolean());
        assertEquals("OPEN", open.path("period").path("status").asString());
        assertEquals(0, open.path("rows").size());

        call(post(base(t) + "/periods/" + october + "/bonus"), t);
        assertEquals(3, monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(t.ws().getId(), october).size(),
                "one MonthlyRank row per snapshot editor");

        JsonNode locked = call(get(ranking(t, october)), t);
        assertTrue(locked.path("rankingAvailable").asBoolean());
        assertFalse(locked.path("fromOldApp").asBoolean());
        assertEquals("LOCKED", locked.path("period").path("status").asString());
        assertEquals("October 2026", locked.path("period").path("name").asString());
        JsonNode rows = locked.path("rows");
        assertEquals(List.of(anh.getId(), bao.getId(), chi.getId()), strings(rows, "userId"));
        assertEquals(List.of(1, 2, 3), ints(rows, "position"));
        assertEquals(List.of(2, 1, 1), ints(rows, "totalTasks"));
        assertEquals("Anh", rows.get(0).path("displayName").asString());
        assertEquals(bao.getUsername(), rows.get(1).path("displayName").asString());
        assertEquals("VND", rows.get(0).path("payoutCurrency").asString());

        assertAmount("1500000", rows.get(0).path("baseVnd"));
        assertEquals(1, rows.get(0).path("bonus").path("rank").asInt());
        assertAmount("10", rows.get(0).path("bonus").path("percent"));
        assertAmount("150000", rows.get(0).path("bonus").path("amount"));
        assertAmount("1650000", rows.get(0).path("total"));
        assertEquals(2, rows.get(1).path("bonus").path("rank").asInt());
        assertAmount("75000", rows.get(1).path("bonusAmount"));
        assertAmount("1575000", rows.get(1).path("total"));
        assertTrue(rows.get(2).path("bonus").isNull());
        assertAmount("0", rows.get(2).path("bonusAmount"));
        assertAmount("800000", rows.get(2).path("total"));
        assertEquals(3, locked.path("totals").path("editorCount").asInt());
        assertAmount("3800000", locked.path("totals").path("base"));
        assertAmount("225000", locked.path("totals").path("bonus"));
        assertAmount("4025000", locked.path("totals").path("total"));

        // The Salary page of the same period: same bonus (tier, amount) and the same total for every editor.
        JsonNode salary = call(get(base(t) + "/periods/" + october), t);
        for (JsonNode row : rows) {
            JsonNode editor = editorRow(salary, row.path("userId").asString());
            assertAmount(editor.path("bonusAmount").decimalValue().toPlainString(), row.path("bonusAmount"));
            assertAmount(editor.path("total").decimalValue().toPlainString(), row.path("total"));
            assertAmount(editor.path("base").decimalValue().toPlainString(), row.path("baseVnd"));
            assertEquals(editor.path("bonus").path("rank").asInt(), row.path("bonus").path("rank").asInt());
        }

        // Revert bonuses: the period's ranks go with the snapshot.
        call(delete(base(t) + "/periods/" + october + "/bonus"), t);
        assertEquals(0, monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(t.ws().getId(), october).size());
        JsonNode reverted = call(get(ranking(t, october)), t);
        assertFalse(reverted.path("rankingAvailable").asBoolean());
        assertEquals(0, reverted.path("rows").size());

        // Lock again, Close: the ranking of a CLOSED period still reads, unchanged.
        call(post(base(t) + "/periods/" + october + "/bonus"), t);
        call(post(base(t) + "/periods/" + october + "/close").content(json(Map.of("reviewed", true))), t);
        JsonNode closed = call(get(ranking(t, october)), t);
        assertEquals("CLOSED", closed.path("period").path("status").asString());
        assertTrue(closed.path("rankingAvailable").asBoolean());
        assertEquals(List.of(anh.getId(), bao.getId(), chi.getId()), strings(closed.path("rows"), "userId"));
        assertAmount("1650000", closed.path("rows").get(0).path("total"));
    }

    @Test
    void legacyRowsOfTheOldApp_show_andALegacyOpenPeriodsLeftoversDoNot() throws Exception {
        Tenant t = tenant("rk_legacy");
        User anh = editor(t, "ed_anh", null);
        User bao = editor(t, "ed_bao", null);
        User penaltyOnly = editor(t, "ed_pen", null);
        // As V80/V81/V82 leave a legacy LOCKED cycle: the old rows keep month/year and are linked to their period.
        PayrollPeriod may = legacyPeriod(t, "Tháng 5/2026", PayrollPeriodStatus.LOCKED, 5);
        legacyRank(t, may, anh, "2000000", 4);
        legacyRank(t, may, bao, "3000000", 5);
        legacyRank(t, may, penaltyOnly, "0", 0);
        legacyBonus(t, may, bao, 1, "10", "300000");
        // A legacy OPEN cycle never locked: its leftover row is not a ranking (the Lock will replace it).
        PayrollPeriod june = legacyPeriod(t, "Tháng 6/2026", PayrollPeriodStatus.OPEN, 6);
        legacyRank(t, june, anh, "100", 1);

        JsonNode legacy = call(get(ranking(t, may.getId())), t);
        assertTrue(legacy.path("rankingAvailable").asBoolean());
        assertTrue(legacy.path("fromOldApp").asBoolean(), "rows the old app wrote (isLocked = true)");
        assertEquals(5, legacy.path("period").path("legacyMonth").asInt());
        JsonNode rows = legacy.path("rows");
        assertEquals(List.of(bao.getId(), anh.getId(), penaltyOnly.getId()), strings(rows, "userId"));
        assertEquals(1, rows.get(0).path("bonus").path("rank").asInt());
        assertAmount("3300000", rows.get(0).path("total"));
        assertAmount("2000000", rows.get(1).path("total"));
        assertEquals(0, rows.get(2).path("totalTasks").asInt());

        JsonNode open = call(get(ranking(t, june.getId())), t);
        assertFalse(open.path("rankingAvailable").asBoolean());
        assertEquals(0, open.path("rows").size());

        // The cutover's own cycle is a legacy period too (legacyMonth set); locked in THIS app, it is not "from the old app".
        taskRepository.save(task(t, june, bao, TaskStatusCatalog.COMPLETED, "700000"));
        call(post(base(t) + "/periods/" + june.getId() + "/bonus"), t);
        JsonNode lockedHere = call(get(ranking(t, june.getId())), t);
        assertTrue(lockedHere.path("rankingAvailable").asBoolean());
        assertFalse(lockedHere.path("fromOldApp").asBoolean());
        assertEquals(6, lockedHere.path("period").path("legacyMonth").asInt());
        assertEquals(List.of(bao.getId()), strings(lockedHere.path("rows"), "userId"), "the leftover old row was replaced");
        assertAmount("700000", lockedHere.path("rows").get(0).path("baseVnd"));
    }

    @Test
    void legacyPeriodTheOldAppNeverRanked_listsItsRebuiltSnapshotLikeTheSalaryPage_andOldTiersStayOnTheirRows() throws Exception {
        Tenant t = tenant("rk_rebuilt");
        User anh = editor(t, "ed_anh", null);
        User bao = editor(t, "ed_bao", null);
        // V80 locked July because of a PAID payment; the old app never ranked it (no MonthlyRank row) while V82 rebuilt a full
        // snapshot (reconstructed) — the Salary page pays both editors.
        PayrollPeriod july = legacyPeriod(t, "Tháng 7/2026", PayrollPeriodStatus.LOCKED, 7);
        Task a1 = taskRepository.save(task(t, july, anh, TaskStatusCatalog.COMPLETED, "600000"));
        Task a2 = taskRepository.save(task(t, july, anh, TaskStatusCatalog.COMPLETED, "100000"));
        Task b1 = taskRepository.save(task(t, july, bao, TaskStatusCatalog.COMPLETED, "900000"));
        rebuiltItem(t, july, a1, anh);
        rebuiltItem(t, july, a2, anh);
        rebuiltItem(t, july, b1, bao);

        JsonNode rebuilt = call(get(ranking(t, july.getId())), t);
        assertTrue(rebuilt.path("rankingAvailable").asBoolean());
        assertTrue(rebuilt.path("fromOldApp").asBoolean(), "a rebuilt (reconstructed) snapshot");
        JsonNode rows = rebuilt.path("rows");
        assertEquals(List.of(bao.getId(), anh.getId()), strings(rows, "userId"));
        assertEquals(List.of(1, 2), ints(rows, "totalTasks"));
        assertEquals(2, rebuilt.path("totals").path("editorCount").asInt());
        JsonNode salary = call(get(base(t) + "/periods/" + july.getId()), t);
        assertEquals(2, salary.path("editors").size(), salary.toString());
        for (JsonNode row : rows) {
            JsonNode editor = editorRow(salary, row.path("userId").asString());
            assertAmount(editor.path("base").decimalValue().toPlainString(), row.path("baseVnd"));
            assertAmount(editor.path("total").decimalValue().toPlainString(), row.path("total"));
        }

        // Round E2 (owner Q2): an old-app ranking whose tiers disagree with the stored bases is ordered by money like every
        // period — Bao (2 000 000) first — and each row keeps the bonus the old app gave (Bao's tier 2, Anh's tier 1).
        PayrollPeriod april = legacyPeriod(t, "Tháng 4/2026", PayrollPeriodStatus.LOCKED, 4);
        legacyRank(t, april, anh, "1000000", 3);
        legacyRank(t, april, bao, "2000000", 2);
        legacyBonus(t, april, anh, 1, "10", "100000");
        legacyBonus(t, april, bao, 2, "5", "100000");
        JsonNode old = call(get(ranking(t, april.getId())), t);
        assertTrue(old.path("fromOldApp").asBoolean());
        assertEquals(List.of(bao.getId(), anh.getId()), strings(old.path("rows"), "userId"));
        assertEquals(List.of(1, 2), ints(old.path("rows"), "position"));
        assertEquals(2, old.path("rows").get(0).path("bonus").path("rank").asInt());
        assertAmount("2100000", old.path("rows").get(0).path("total"));
        assertEquals(1, old.path("rows").get(1).path("bonus").path("rank").asInt());
        assertAmount("1100000", old.path("rows").get(1).path("total"));
    }

    @Test
    void lockedPeriodWithAdjustments_offRanksByTaskPay_onAddsThem_andListsAnAdjustmentOnlyEditor_openStaysEmpty() throws Exception {
        Tenant t = tenant("rk_adj");
        User anh = editor(t, "ed_anh", null);
        User bao = editor(t, "ed_bao", null);
        User chi = editor(t, "ed_chi", null);
        User dan = editor(t, "ed_dan", null);
        call(patch("/api/v1/profiles/" + t.profile().getId() + "/bonus-config").content(json(Map.of("tiers", List.of(
                Map.of("rank", 1, "enabled", true, "percent", 10),
                Map.of("rank", 2, "enabled", true, "percent", 5))))), t);
        String october = createPeriod(t, "October 2026");
        String november = createPeriod(t, "November 2026");
        PayrollPeriod period = payrollPeriodRepository.findById(october).orElseThrow();
        taskRepository.save(task(t, period, anh, TaskStatusCatalog.COMPLETED, "1000000"));
        taskRepository.save(task(t, period, anh, TaskStatusCatalog.COMPLETED, "500000"));
        taskRepository.save(task(t, period, bao, TaskStatusCatalog.COMPLETED, "1200000"));
        taskRepository.save(task(t, period, chi, TaskStatusCatalog.COMPLETED, "800000"));
        // Adjustments while October is OPEN: Bao +500 000, Anh -200 000, Dan +300 000 (Dan has no task in October).
        adjust(t, october, bao, 500000);
        adjust(t, october, anh, -200000);
        adjust(t, october, dan, 300000);
        call(post(base(t) + "/periods/" + october + "/bonus"), t);

        // The default (V87): adjustments are not counted — task pay only, the Lock's order, position n = tier n.
        assertFalse(call(get(settings(t)), t).path("monthlyRankCountsAdjustments").asBoolean());
        JsonNode off = call(get(ranking(t, october)), t);
        assertFalse(off.path("adjustmentsCounted").asBoolean());
        JsonNode offRows = off.path("rows");
        assertEquals(List.of(anh.getId(), bao.getId(), chi.getId()), strings(offRows, "userId"));
        assertEquals(List.of(1, 2), List.of(offRows.get(0).path("bonus").path("rank").asInt(),
                offRows.get(1).path("bonus").path("rank").asInt()));
        assertAmount("150000", offRows.get(0).path("bonusAmount"));
        assertAmount("60000", offRows.get(1).path("bonusAmount"));
        for (JsonNode row : offRows) {
            assertTrue(row.path("adjustmentsVnd").isNull(), row.toString());
            assertAmount(row.path("baseVnd").decimalValue().toPlainString(), row.path("rankValueVnd"));
        }
        assertAmount("1650000", offRows.get(0).path("total"));
        assertTrue(off.path("totals").path("adjustments").isNull());
        assertAmount("3710000", off.path("totals").path("total"));

        // An admin switches it on (Agency settings > General > Payroll).
        JsonNode saved = call(patch(settings(t)).content(json(Map.of("monthlyRankCountsAdjustments", true))), t);
        assertTrue(saved.path("monthlyRankCountsAdjustments").asBoolean());

        JsonNode on = call(get(ranking(t, october)), t);
        assertTrue(on.path("adjustmentsCounted").asBoolean());
        JsonNode rows = on.path("rows");
        // Bao 1 200 000 + 500 000; Anh 1 500 000 - 200 000; Chi 800 000; Dan 0 + 300 000 (adjustments only, 0 tasks).
        assertEquals(List.of(bao.getId(), anh.getId(), chi.getId(), dan.getId()), strings(rows, "userId"));
        assertEquals(List.of(1, 2, 3, 4), ints(rows, "position"));
        assertEquals(List.of(1, 2, 1, 0), ints(rows, "totalTasks"));
        assertAmount("500000", rows.get(0).path("adjustmentsVnd"));
        assertAmount("1700000", rows.get(0).path("rankValueVnd"));
        assertEquals(2, rows.get(0).path("bonus").path("rank").asInt(), "the bonus given at Lock, now at position 1");
        assertAmount("60000", rows.get(0).path("bonusAmount")); // never recomputed on the new value
        assertAmount("1760000", rows.get(0).path("total"));
        assertAmount("-200000", rows.get(1).path("adjustmentsVnd"));
        assertEquals(1, rows.get(1).path("bonus").path("rank").asInt());
        assertAmount("1450000", rows.get(1).path("total"));
        assertAmount("0", rows.get(2).path("adjustmentsVnd"));
        assertAmount("0", rows.get(3).path("baseVnd"));
        assertAmount("300000", rows.get(3).path("total"));
        assertEquals(4, on.path("totals").path("editorCount").asInt());
        assertAmount("3500000", on.path("totals").path("base"));
        assertAmount("600000", on.path("totals").path("adjustments"));
        assertAmount("210000", on.path("totals").path("bonus"));
        assertAmount("4310000", on.path("totals").path("total"));

        // With adjustments counted, every row's total is what the Salary page pays that editor.
        JsonNode salary = call(get(base(t) + "/periods/" + october), t);
        for (JsonNode row : rows) {
            JsonNode editor = editorRow(salary, row.path("userId").asString());
            assertAmount(editor.path("total").decimalValue().toPlainString(), row.path("total"));
        }
        // The stored bonuses did not move.
        assertEquals(2, monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(t.ws().getId(), october).size());

        // An OPEN period has no ranking whatever the switch, and says which way it would be taken.
        JsonNode open = call(get(ranking(t, november)), t);
        assertFalse(open.path("rankingAvailable").asBoolean());
        assertTrue(open.path("adjustmentsCounted").asBoolean());
        assertEquals(0, open.path("rows").size());

        // Off again: back to the task-pay order.
        call(patch(settings(t)).content(json(Map.of("monthlyRankCountsAdjustments", false))), t);
        JsonNode offAgain = call(get(ranking(t, october)), t);
        assertFalse(offAgain.path("adjustmentsCounted").asBoolean());
        assertEquals(List.of(anh.getId(), bao.getId(), chi.getId()), strings(offAgain.path("rows"), "userId"));

        // V87 ran on this database (the chain boots with it).
        Boolean v87 = jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version = '87'", Boolean.class);
        assertNotNull(v87);
        assertTrue(v87);
    }

    @Test
    void readRule_isTheSalaryPages_memberAndWorkspaceAdminWithoutProfileAdminAre1103_foreignPeriodIs1603() throws Exception {
        Tenant mine = tenant("rk_mine");
        Tenant theirs = tenant("rk_theirs");
        String myPeriod = createPeriod(mine, "October 2026");
        String theirPeriod = createPeriod(theirs, "October 2026");

        User member = editor(mine, "rk_member", null);
        expectError(get(ranking(mine, myPeriod)), bearer(member), 403, 1103);

        // A workspace ADMIN who is not a Profile ADMIN cannot read pay (the Salary page's rule).
        User wsAdmin = user("rk_wsadmin");
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(wsAdmin.getId()).workspaceId(mine.ws().getId())
                .role(WorkspaceRole.ADMIN).build()));
        expectError(get(ranking(mine, myPeriod)), bearer(wsAdmin), 403, 1103);

        // Another workspace: the generic 1103 for a real one and for a random id alike.
        expectError(get(ranking(theirs, theirPeriod)), mine.bearer(), 403, 1103);
        expectError(get("/api/v1/workspaces/" + UUID.randomUUID() + "/payroll/periods/" + theirPeriod + "/ranking"),
                mine.bearer(), 403, 1103);
        // Another workspace's period through my workspace, or a random period id: 1603 for both.
        expectError(get(ranking(mine, theirPeriod)), mine.bearer(), 404, 1603);
        expectError(get(ranking(mine, UUID.randomUUID().toString())), mine.bearer(), 404, 1603);

        assertEquals("OPEN", call(get(ranking(mine, myPeriod)), mine).path("period").path("status").asString());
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

    private User editor(Tenant t, String tag, String nickname) {
        User u = user(tag);
        if (nickname != null) {
            u.setNickname(nickname);
            u = userRepository.save(u);
        }
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(u.getId()).workspaceId(t.ws().getId())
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

    private static Task task(Tenant t, PayrollPeriod period, User assignee, String status, String value) {
        return Task.builder().title("T_" + UUID.randomUUID()).workspaceId(t.ws().getId()).profileId(t.profile().getId())
                .payrollPeriodId(period.getId()).assigneeId(assignee.getId())
                .status(status).value(new BigDecimal(value))
                .completedAt(TaskStatusCatalog.COMPLETED.equals(status) ? LocalDateTime.now() : null)
                .isArchived(false).version(0).build();
    }

    private PayrollPeriod legacyPeriod(Tenant t, String name, PayrollPeriodStatus status, int month) {
        LocalDateTime now = LocalDateTime.now();
        return payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(t.ws().getId()).profileId(t.profile().getId())
                .name(name).status(status).openedAt(now).lockedAt(status.isLockedOrClosed() ? now : null)
                .legacyMonth(month).legacyYear(2026).build());
    }

    private void legacyRank(Tenant t, PayrollPeriod period, User user, String base, int tasks) {
        monthlyRankRepository.save(MonthlyRank.builder().userId(user.getId()).workspaceId(t.ws().getId())
                .profileId(t.profile().getId()).payrollPeriodId(period.getId()).month(period.getLegacyMonth())
                .year(period.getLegacyYear()).baseVnd(new BigDecimal(base)).payoutCurrency("VND").totalTasks(tasks)
                .isLocked(true).build());
    }

    /** A snapshot row as V82 rebuilds it for a legacy LOCKED period (the task's current value, {@code reconstructed}). */
    private void rebuiltItem(Tenant t, PayrollPeriod period, Task task, User assignee) {
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId()).workspaceId(t.ws().getId())
                .kind(PayrollPeriodItemKind.TASK).taskId(task.getId()).assigneeId(assignee.getId()).valueVnd(task.getValue())
                .title(task.getTitle()).completedAt(task.getCompletedAt()).reconstructed(true).build());
    }

    private void legacyBonus(Tenant t, PayrollPeriod period, User user, int tier, String percent, String amount) {
        monthlyBonusRepository.save(MonthlyBonus.builder().userId(user.getId()).workspaceId(t.ws().getId())
                .profileId(t.profile().getId()).payrollPeriodId(period.getId()).month(period.getLegacyMonth())
                .year(period.getLegacyYear()).rank(tier).revenue(BigDecimal.ONE).bonusPercent(new BigDecimal(percent))
                .bonusAmount(new BigDecimal(amount)).executionTimeHours(0d).calculatedAt(LocalDateTime.now()).build());
    }

    private static String base(Tenant t) {
        return "/api/v1/workspaces/" + t.ws().getId() + "/payroll";
    }

    private static String ranking(Tenant t, String periodId) {
        return base(t) + "/periods/" + periodId + "/ranking";
    }

    private static String settings(Tenant t) {
        return "/api/v1/workspaces/" + t.ws().getId() + "/settings";
    }

    /** An adjustment through the route (the period must be OPEN). */
    private void adjust(Tenant t, String periodId, User editor, long amountVnd) throws Exception {
        call(post(base(t) + "/periods/" + periodId + "/adjustments").content(json(Map.of("userId", editor.getId(),
                "amountVnd", amountVnd, "reason", "ke2 test adjustment"))), t);
    }

    private String createPeriod(Tenant t, String name) throws Exception {
        return call(post(base(t) + "/periods").content(json(Map.of("name", name))), t).path("id").asString();
    }

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Tenant t) throws Exception {
        MvcResult result = mockMvc.perform(request.with(csrf()).header("Authorization", t.bearer())
                .contentType("application/json")).andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(200, result.getResponse().getStatus(), body);
        return objectMapper.readTree(body).path("data");
    }

    private void expectError(MockHttpServletRequestBuilder request, String bearer, int httpStatus, int code) throws Exception {
        MvcResult result = mockMvc.perform(request.with(csrf()).header("Authorization", bearer).contentType("application/json"))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(httpStatus, result.getResponse().getStatus(), body);
        assertEquals(code, objectMapper.readTree(body).path("code").asInt(), body);
    }

    private static JsonNode editorRow(JsonNode detail, String userId) {
        for (JsonNode n : detail.path("editors")) {
            if (userId.equals(n.path("userId").asString())) {
                return n;
            }
        }
        throw new AssertionError("editor " + userId + " not on the Salary page: " + detail);
    }

    private static void assertAmount(String expected, JsonNode actual) {
        assertTrue(actual.isNumber(), "not a number: " + actual);
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), "expected " + expected + " but was " + actual);
    }

    private static List<String> strings(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : array) {
            out.add(n.path(field).asString());
        }
        return out;
    }

    private static List<Integer> ints(JsonNode array, String field) {
        List<Integer> out = new ArrayList<>();
        for (JsonNode n : array) {
            out.add(n.path(field).asInt());
        }
        return out;
    }
}
