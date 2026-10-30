package xyz.hustlytasker.payroll;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.support.TestAccess;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStaffNotifier;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusNotices;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * BE-SAL (owner decision D2, plan §9.1): the salary lockdown, proved over HTTP for the three callers who must never see other
 * people's pay — an Editor (workspace MEMBER), a Supervisor who is not an agency admin (workspace ADMIN, Profile USER, the role
 * default VIEW_MONEY = OFF) and a stranger. Every amount in the fixture has its own digits, so a response is scanned for the
 * figures that are not the caller's own ({@link #assertNoPay}) as well as checked field by field.
 *
 * <p>Covers: the Salary reads (detail, ranking, discrepancies), every payroll write, the period list, the own routes
 * ({@code me/pending}, {@code users/me/payroll}, the new {@code me/items}), the monthly export, the member unpaid-pay check,
 * task payloads (list, detail, Global aggregate, marketplace, calendar), the money-sort refusal of task lists, and the
 * Notification log's wage sentence.
 */
class PayrollOwnPayLockdownIntegrationTest extends AbstractIntegrationTest {

    // Editor A — their own figures.
    static final String A_PENDING = "1234567";
    static final String A_OVERDUE = "2345678";
    static final String A_DONE = "3456789";
    static final String A_ADJUSTMENT = "-23456";
    // Editor B — never visible to A or to the Supervisor.
    static final String B_PENDING = "9876543";
    static final String B_OVERDUE = "6543219";
    static final String B_DONE = "7654322";
    // The Supervisor's own task, and the open marketplace task (nobody's yet).
    static final String SUP_OWN = "4567891";
    static final String POOL = "5678912";
    // Client money on every task.
    static final String JOB_PRICE_USD = "8123457";
    static final String PROFIT_VND = "8234567";
    static final String CLIENT_PRICE = "8345671";
    // Agency-wide sums (readers only): Completed, pending and Quá hạn of the whole board.
    static final String TOTAL_DONE = "11111111";
    static final String TOTAL_PENDING = "15679001";
    static final String TOTAL_OVERDUE = "8888897";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired private PayrollRepository payrollRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private TaskStatusNotices taskStatusNotices;

    private record Agency(Profile profile, Workspace ws, PayrollPeriod october, User owner, User supervisor, User editorA,
                          User editorB, User stranger, Task aPending, Task aOverdue, Task aDone, Task bPending,
                          Task bOverdue, Task bDone, Task supOwn, Task pool) {
        String wsPath() {
            return "/api/v1/workspaces/" + ws.getId();
        }

        String periodPath(PayrollPeriod period) {
            return wsPath() + "/payroll/periods/" + period.getId();
        }
    }

    // ============================================================================================== 1. Salary reads

    @Test
    void salaryReads_detailRankingDiscrepancies_areRefusedWithTheGeneric1103_andCarryNoPay() throws Exception {
        Agency a = agency("sal_reads");
        for (User caller : List.of(a.editorA(), a.supervisor(), a.stranger())) {
            for (String suffix : List.of("", "/ranking", "/discrepancies")) {
                MvcResult result = mockMvc.perform(get(a.periodPath(a.october()) + suffix)
                        .header("Authorization", bearer(caller))).andReturn();
                assertCode(result, 403, 1103);
                assertNoPay(body(result), everyAmount());
            }
        }
        // The reader keeps today's access.
        JsonNode page = data(mockMvc.perform(get(a.periodPath(a.october())).header("Authorization", bearer(a.owner())))
                .andReturn(), 200);
        assertTrue(page.get("editors").size() >= 3, page.toString());
    }

    // ============================================================================================== 2. Payroll writes

    @Test
    void payrollWrites_areRefusedForTheEditorAndTheSupervisor_andChangeNothing() throws Exception {
        Agency a = agency("sal_writes");
        String period = a.periodPath(a.october());
        String bId = a.editorB().getId();
        long itemsBefore = payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(
                a.ws().getId(), a.october().getId()).size();

        for (User caller : List.of(a.editorA(), a.supervisor())) {
            // The Editor fails the board-ADMIN check (1103); the Supervisor passes it and fails the agency-admin check of
            // the same guard (1102, the profile-scope denial). Either way: refused, nothing written, no figure returned.
            int code = caller == a.editorA() ? 1103 : 1102;
            List<MockHttpServletRequestBuilder> writes = List.of(
                    json(post(a.wsPath() + "/payroll/periods"), Map.of("name", "Sneaky " + UUID.randomUUID())),
                    json(patch(period), Map.of("name", "Renamed " + UUID.randomUUID())),
                    delete(period),
                    post(period + "/bonus"),
                    delete(period + "/bonus"),
                    json(post(period + "/close"), Map.of("reviewed", true)),
                    json(post(period + "/payments"), Map.of("userId", bId)),
                    json(delete(period + "/payments/" + bId), Map.of("reason", "probe")),
                    json(post(period + "/adjustments"), Map.of("userId", bId, "amountVnd", 100, "reason", "probe")),
                    delete(period + "/adjustments/" + UUID.randomUUID()),
                    json(put(a.wsPath() + "/payroll/members/" + bId + "/payout-currency"), Map.of("currency", "USD")));
            for (MockHttpServletRequestBuilder write : writes) {
                MvcResult result = mockMvc.perform(write.with(csrf()).header("Authorization", bearer(caller))).andReturn();
                assertCode(result, 403, code);
                assertNoPay(body(result), everyAmount());
            }
            // Bonus tiers are the agency's (Profile ADMIN): 1102 for both.
            assertCode(mockMvc.perform(get("/api/v1/profiles/" + a.profile().getId() + "/bonus-config")
                    .header("Authorization", bearer(caller))).andReturn(), 403, 1102);
            assertCode(mockMvc.perform(json(patch("/api/v1/profiles/" + a.profile().getId() + "/bonus-config"),
                            Map.of("tiers", List.of(Map.of("rank", 1, "enabled", true, "percent", 50))))
                    .with(csrf()).header("Authorization", bearer(caller))).andReturn(), 403, 1102);
        }

        PayrollPeriod after = payrollPeriodRepository.findById(a.october().getId()).orElseThrow();
        assertEquals(PayrollPeriodStatus.OPEN, after.getStatus());
        assertEquals(a.october().getName(), after.getName());
        assertEquals(itemsBefore, payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(
                a.ws().getId(), a.october().getId()).size());
        assertEquals(1, payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(a.ws().getId()).size());
    }

    // ============================================================================================== 3. Period list

    @Test
    void periodList_carriesNoMoneyForTheEditorOrTheSupervisor_butKeepsItForTheReader() throws Exception {
        Agency a = agency("sal_list");
        for (User caller : List.of(a.editorA(), a.supervisor())) {
            MvcResult result = mockMvc.perform(get(a.wsPath() + "/payroll/periods").header("Authorization", bearer(caller)))
                    .andReturn();
            JsonNode data = data(result, 200);
            JsonNode row = data.get("periods").get(0);
            assertTrue(row.get("payTotalVnd").isNull(), row.toString());
            assertTrue(row.get("bonusTotalVnd").isNull(), row.toString());
            assertNoPay(body(result), everyAmount());
        }
        JsonNode asOwner = data(mockMvc.perform(get(a.wsPath() + "/payroll/periods").header("Authorization", bearer(a.owner())))
                .andReturn(), 200);
        assertAmount(TOTAL_DONE, asOwner.get("periods").get(0).get("payTotalVnd"));
    }

    // ============================================================================================== 4. Own routes

    @Test
    void myPending_andMyHistory_areTheCallersOwnOnly_whateverIsAskedFor() throws Exception {
        Agency a = agency("sal_own");
        PayrollPeriod september = period(a, "September " + UUID.randomUUID(), PayrollPeriodStatus.LOCKED);
        paid(a, september, a.editorA(), "1111119");
        paid(a, september, a.editorB(), "2222229");

        MvcResult mine = mockMvc.perform(get(a.wsPath() + "/payroll/me/pending").header("Authorization", bearer(a.editorA())))
                .andReturn();
        JsonNode pending = data(mine, 200);
        assertEquals(a.editorA().getId(), pending.get("userId").asString());
        assertAmount(A_PENDING, pending.get("pendingRevenue"));
        assertNoPay(body(mine), othersOf(a, a.editorA()));
        assertFalse(body(mine).contains(a.editorB().getId()), body(mine));

        MvcResult supervisor = mockMvc.perform(get(a.wsPath() + "/payroll/me/pending")
                .header("Authorization", bearer(a.supervisor()))).andReturn();
        assertAmount(SUP_OWN, data(supervisor, 200).get("pendingRevenue"));
        assertNoPay(body(supervisor), othersOf(a, a.supervisor()));

        // users/me/payroll: the caller's own payments only — a userId in the query is not a parameter of this route.
        for (String url : List.of("/api/v1/users/me/payroll", "/api/v1/users/me/payroll?userId=" + a.editorB().getId())) {
            MvcResult history = mockMvc.perform(get(url).header("Authorization", bearer(a.editorA()))).andReturn();
            JsonNode rows = data(history, 200);
            assertEquals(1, rows.size(), rows.toString());
            assertEquals(a.editorA().getId(), rows.get(0).get("userId").asString());
            assertFalse(body(history).contains(a.editorB().getId()), body(history));
            assertNoPay(body(history), "2222229");
        }
    }

    @Test
    void myItems_openPeriod_listsTheCallersRowsByBucket_andEachBucketMatchesMePending() throws Exception {
        Agency a = agency("sal_items");
        adjustment(a, a.october(), a.editorA(), A_ADJUSTMENT, "Late delivery");
        adjustment(a, a.october(), a.editorB(), "-9182736", "B's own deduction");

        MvcResult result = mockMvc.perform(get(a.wsPath() + "/payroll/me/items").header("Authorization", bearer(a.editorA())))
                .andReturn();
        JsonNode items = data(result, 200);
        assertEquals(a.ws().getId(), items.get("workspaceId").asString());
        assertEquals(a.october().getId(), items.get("payrollPeriodId").asString());
        assertEquals("OPEN", items.get("periodStatus").asString());
        assertEquals("LIVE", items.get("source").asString());
        assertFalse(items.get("paid").asBoolean());
        assertEquals("VND", items.get("payoutCurrency").asString());

        Map<String, List<JsonNode>> byBucket = byBucket(items);
        assertEquals(List.of(a.aPending().getId()), taskIds(byBucket.get("IN_PROGRESS")));
        assertEquals(List.of(a.aOverdue().getId()), taskIds(byBucket.get("NOT_COUNTED_OVERDUE")));
        List<JsonNode> approved = byBucket.get("APPROVED");
        assertEquals(2, approved.size(), approved.toString());
        assertEquals("TASK", approved.get(0).get("kind").asString());
        assertEquals(a.aDone().getId(), approved.get(0).get("taskId").asString());
        assertEquals(TaskStatusCatalog.COMPLETED, approved.get(0).get("status").asString());
        assertEquals("ADJUSTMENT", approved.get(1).get("kind").asString());
        assertEquals("Late delivery", approved.get(1).get("reason").asString());
        assertTrue(approved.get(1).get("status").isNull());
        assertEquals(a.aPending().getTitle(), byBucket.get("IN_PROGRESS").get(0).get("title").asString());

        // Each bucket sums to the matching me/pending figure.
        JsonNode pending = data(mockMvc.perform(get(a.wsPath() + "/payroll/me/pending")
                .header("Authorization", bearer(a.editorA()))).andReturn(), 200);
        assertEquals(0, sum(byBucket.get("IN_PROGRESS")).compareTo(pending.get("pendingRevenue").decimalValue()));
        assertEquals(0, sum(byBucket.get("NOT_COUNTED_OVERDUE")).compareTo(pending.get("overdueExcludedRevenue").decimalValue()));
        assertEquals(0, sum(approved).compareTo(pending.get("approvedRevenue").decimalValue()));

        // Only the contract's fields; no client money, no other person.
        for (JsonNode item : items.get("items")) {
            Set<String> fields = new HashSet<>(objectMapper.convertValue(item, Map.class).keySet());
            assertEquals(Set.of("kind", "taskId", "title", "status", "bucket", "brandName", "projectName", "valueVnd", "reason",
                    "deadline", "deadlineAllDay", "deadlineTimeZone"), fields, item.toString());
        }
        String raw = body(result);
        assertNoPay(raw, othersOf(a, a.editorA()));
        assertNoPay(raw, "9182736");
        assertFalse(raw.contains(a.editorB().getId()) || raw.contains(a.supervisor().getId()), raw);

        // The Supervisor (not an agency admin) gets the same own-only screen.
        MvcResult asSupervisor = mockMvc.perform(get(a.wsPath() + "/payroll/me/items")
                .header("Authorization", bearer(a.supervisor()))).andReturn();
        JsonNode supItems = data(asSupervisor, 200).get("items");
        assertEquals(1, supItems.size(), supItems.toString());
        assertEquals(a.supOwn().getId(), supItems.get(0).get("taskId").asString());
        assertAmount(SUP_OWN, supItems.get(0).get("valueVnd"));
        assertNoPay(body(asSupervisor), othersOf(a, a.supervisor()));
    }

    @Test
    void myItems_lockedPeriod_readsTheCallersSnapshot_keepsLiveWork_andStaysListedOncePaid() throws Exception {
        Agency a = agency("sal_items_lock");
        PayrollPeriod september = period(a, "September " + UUID.randomUUID(), PayrollPeriodStatus.LOCKED);
        Task aSnapshot = snapshotTask(a, september, a.editorA(), "3141593", "Brand S", "Project S");
        snapshotTask(a, september, a.editorB(), "2718283", "Brand S", "Project S");
        adjustment(a, september, a.editorA(), "-161803", "Correction after lock");
        Task aUnfinished = task(a, september, a.editorA(), TaskStatusCatalog.IN_PROGRESS, "1414213", "Unfinished");
        // The live task changed after the Lock (its pay was edited): the snapshot row still reads as what the Lock paid.
        jdbc.update("UPDATE \"Task\" SET value = 1, \"wageVND\" = 1 WHERE id = ?", aSnapshot.getId());

        String url = a.wsPath() + "/payroll/me/items?periodId=" + september.getId();
        MvcResult result = mockMvc.perform(get(url).header("Authorization", bearer(a.editorA()))).andReturn();
        JsonNode items = data(result, 200);
        assertEquals("SNAPSHOT", items.get("source").asString());
        assertEquals("LOCKED", items.get("periodStatus").asString());
        Map<String, List<JsonNode>> byBucket = byBucket(items);
        assertEquals(List.of(aUnfinished.getId()), taskIds(byBucket.get("IN_PROGRESS")));
        assertTrue(byBucket.get("NOT_COUNTED_OVERDUE").isEmpty());
        List<JsonNode> approved = byBucket.get("APPROVED");
        assertEquals(2, approved.size(), approved.toString());
        assertEquals(aSnapshot.getId(), approved.get(0).get("taskId").asString());
        assertEquals(TaskStatusCatalog.COMPLETED, approved.get(0).get("status").asString());
        assertEquals("Brand S", approved.get(0).get("brandName").asString());
        assertEquals("Project S", approved.get(0).get("projectName").asString());
        assertAmount("3141593", approved.get(0).get("valueVnd"));
        assertEquals("Correction after lock", approved.get(1).get("reason").asString());
        assertNoPay(body(result), "2718283");

        JsonNode pending = data(mockMvc.perform(get(a.wsPath() + "/payroll/me/pending?periodId=" + september.getId())
                .header("Authorization", bearer(a.editorA()))).andReturn(), 200);
        assertEquals(0, sum(byBucket.get("IN_PROGRESS")).compareTo(pending.get("pendingRevenue").decimalValue()));
        assertEquals(0, sum(approved).compareTo(pending.get("approvedRevenue").decimalValue()));

        // Paid: me/pending reports nothing left to pay, the rows still say what made up the pay.
        paid(a, september, a.editorA(), "2979790");
        JsonNode paidItems = data(mockMvc.perform(get(url).header("Authorization", bearer(a.editorA()))).andReturn(), 200);
        assertTrue(paidItems.get("paid").asBoolean());
        assertEquals(3, paidItems.get("items").size(), paidItems.toString());
        JsonNode paidPending = data(mockMvc.perform(get(a.wsPath() + "/payroll/me/pending?periodId=" + september.getId())
                .header("Authorization", bearer(a.editorA()))).andReturn(), 200);
        assertAmount("0", paidPending.get("approvedRevenue"));
    }

    @Test
    void myItems_guard_strangerGetsTheGeneric1103_foreignPeriodIs1603_noPeriodIsEmpty() throws Exception {
        Agency a = agency("sal_items_guard");
        Agency other = agency("sal_items_other");

        String foreign = body(mockMvc.perform(get(a.wsPath() + "/payroll/me/items").header("Authorization", bearer(a.stranger())))
                .andReturn());
        String random = body(mockMvc.perform(get("/api/v1/workspaces/" + UUID.randomUUID() + "/payroll/me/items")
                .header("Authorization", bearer(a.stranger()))).andReturn());
        assertTrue(foreign.contains("\"code\":1103"), foreign);
        assertEquals(foreign, random);

        assertCode(mockMvc.perform(get(a.wsPath() + "/payroll/me/items?periodId=" + other.october().getId())
                .header("Authorization", bearer(a.editorA()))).andReturn(), 404, 1603);

        Workspace empty = workspaceRepository.save(Workspace.builder().name("NoPeriods_" + UUID.randomUUID())
                .profileId(a.profile().getId()).status(WorkspaceStatus.ACTIVE).build());
        join(empty, a.editorA(), WorkspaceRole.MEMBER);
        JsonNode none = data(mockMvc.perform(get("/api/v1/workspaces/" + empty.getId() + "/payroll/me/items")
                .header("Authorization", bearer(a.editorA()))).andReturn(), 200);
        assertTrue(none.get("payrollPeriodId").isNull(), none.toString());
        assertEquals(0, none.get("items").size());
    }

    // ============================================================================================== 5. Export

    @Test
    void monthlyExport_isRefused_editor1103_supervisorWithoutMoney1615_stranger1103() throws Exception {
        Agency a = agency("sal_export");
        String url = a.wsPath() + "/tasks/export/monthly.xlsx";
        assertCode(mockMvc.perform(get(url).header("Authorization", bearer(a.editorA()))).andReturn(), 403, 1103);
        assertCode(mockMvc.perform(get(url).header("Authorization", bearer(a.supervisor()))).andReturn(), 403, 1615);
        assertCode(mockMvc.perform(get(url).header("Authorization", bearer(a.stranger()))).andReturn(), 403, 1103);
    }

    // ============================================================================================== 6. Member unpaid pay

    @Test
    void memberUnpaidPay_editorRefused_supervisorGetsCountsWithoutAmounts() throws Exception {
        Agency a = agency("sal_unpaid");
        String url = a.wsPath() + "/members/" + a.editorB().getId() + "/unpaid-pay";
        assertCode(mockMvc.perform(get(url).header("Authorization", bearer(a.editorA()))).andReturn(), 403, 1103);

        MvcResult result = mockMvc.perform(get(url).header("Authorization", bearer(a.supervisor()))).andReturn();
        JsonNode data = data(result, 200);
        assertTrue(data.get("hasUnpaidPay").asBoolean(), data.toString());
        assertTrue(data.get("amountVnd").isNull(), data.toString());
        for (JsonNode line : data.get("periods")) {
            assertTrue(line.get("amountVnd").isNull(), line.toString());
        }
        assertNoPay(body(result), everyAmount());
    }

    // ============================================================================================== 7. Task payloads

    @Test
    void taskPayloads_listDetailGlobalMarketplaceCalendar_neverCarryAnotherPersonsPay() throws Exception {
        Agency a = agency("sal_tasks");

        // The Supervisor (board ADMIN) sees every task of the board, with its own pay and nobody else's.
        MvcResult list = mockMvc.perform(get(a.wsPath() + "/tasks?size=100").header("Authorization", bearer(a.supervisor())))
                .andReturn();
        JsonNode rows = data(list, 200).get("content");
        Set<String> seen = new HashSet<>();
        for (JsonNode row : rows) {
            seen.add(row.get("id").asString());
            boolean own = a.supervisor().getId().equals(text(row.get("assigneeId")));
            assertTrue(row.get("jobPriceUSD").isNull() && row.get("profitVND").isNull() && row.get("clientPrice").isNull()
                    && row.get("exchangeRate").isNull(), row.toString());
            if (own) {
                assertAmount(SUP_OWN, row.get("wageVND"));
            } else {
                assertTrue(row.get("wageVND").isNull() && row.get("editorAmount").isNull(), row.toString());
            }
        }
        assertTrue(seen.containsAll(Set.of(a.bPending().getId(), a.bDone().getId(), a.aDone().getId())), seen.toString());
        assertNoPay(body(list), othersOf(a, a.supervisor()));

        MvcResult detail = mockMvc.perform(get("/api/v1/tasks/" + a.bDone().getId()).header("Authorization", bearer(a.supervisor())))
                .andReturn();
        JsonNode task = data(detail, 200);
        for (String field : List.of("value", "wageVND", "editorAmount", "jobPriceUSD", "profitVND", "clientPrice", "exchangeRate")) {
            assertTrue(task.get(field).isNull(), field + " " + task);
        }
        assertNoPay(body(detail), othersOf(a, a.supervisor()));

        // The Editor's list is their own tasks; another person's task is not found.
        MvcResult editorList = mockMvc.perform(get(a.wsPath() + "/tasks?size=100").header("Authorization", bearer(a.editorA())))
                .andReturn();
        for (JsonNode row : data(editorList, 200).get("content")) {
            assertEquals(a.editorA().getId(), row.get("assigneeId").asString(), row.toString());
        }
        assertNoPay(body(editorList), othersOf(a, a.editorA()));
        assertEquals(404, mockMvc.perform(get("/api/v1/tasks/" + a.bDone().getId()).header("Authorization", bearer(a.editorA())))
                .andReturn().getResponse().getStatus());

        // Global aggregate, marketplace and calendar: the same rule.
        for (User caller : List.of(a.editorA(), a.supervisor())) {
            for (String url : List.of("/api/v1/profiles/" + a.profile().getId() + "/tasks?size=100",
                    a.wsPath() + "/marketplace/tasks?size=100", a.wsPath() + "/calendar/tasks")) {
                MvcResult result = mockMvc.perform(get(url).header("Authorization", bearer(caller))).andReturn();
                assertEquals(200, result.getResponse().getStatus(), url + " " + body(result));
                assertNoPay(body(result), othersOf(a, caller));
            }
        }
        MvcResult market = mockMvc.perform(get(a.wsPath() + "/marketplace/tasks").header("Authorization", bearer(a.editorA())))
                .andReturn();
        JsonNode open = data(market, 200).get("content");
        assertEquals(1, open.size(), open.toString());
        assertTrue(open.get(0).get("wageVND").isNull(), open.toString());
    }

    @Test
    void taskLists_refuseToSortByPayOrPrice_forEveryCaller_soTheOrderNeverRanksMaskedFigures() throws Exception {
        Agency a = agency("sal_sort");
        for (User caller : List.of(a.supervisor(), a.owner())) {
            for (String sort : List.of("wageVND,desc", "value", "editorAmount,asc", "jobPriceUSD", "profitVND,desc",
                    "clientPrice", "exchangeRate", "WAGEVND,desc")) {
                assertCode(mockMvc.perform(get(a.wsPath() + "/tasks?sort=" + sort).header("Authorization", bearer(caller)))
                        .andReturn(), 400, 400);
            }
            assertCode(mockMvc.perform(get(a.wsPath() + "/tasks/cancelled?sort=wageVND,desc")
                    .header("Authorization", bearer(caller))).andReturn(), 400, 400);
        }
        assertCode(mockMvc.perform(get(a.wsPath() + "/marketplace/tasks?sort=wageVND,desc")
                .header("Authorization", bearer(a.editorA()))).andReturn(), 400, 400);
        // Other orders keep working.
        assertEquals(200, mockMvc.perform(get(a.wsPath() + "/tasks?sort=deadline,asc&sort=title")
                .header("Authorization", bearer(a.supervisor()))).andReturn().getResponse().getStatus());
        assertEquals(200, mockMvc.perform(get(a.wsPath() + "/tasks/cancelled?sort=updatedAt,desc")
                .header("Authorization", bearer(a.supervisor()))).andReturn().getResponse().getStatus());
    }

    // ============================================================================================== 8. Notification log

    @Test
    void notificationLog_dropsAnotherPersonsWageForASupervisorWithoutMoney_keepsItForMoneyReadersAndTheirOwn() throws Exception {
        Agency a = agency("sal_notice");
        TaskStaffNotifier.Notice forB = taskStatusNotices.completed(a.bDone(), a.ws().getName(), a.owner().getId(), "Nice cut")
                .get(0);
        // Pins the wording the log redacts: the notice the completion paths really send.
        assertTrue(forB.body().contains(" Your wage for this task: 7.654.322 đ."), forB.body());
        notice(forB);
        TaskStaffNotifier.Notice forSupervisor = taskStatusNotices.completed(a.supOwn(), a.ws().getName(), a.owner().getId(),
                null).get(0);
        notice(forSupervisor);
        // A pay agreed in another currency is quoted as agreed ("4,321.75 USD"): the same sentence, the same rule.
        Task bUsd = task(a, a.october(), a.editorB(), TaskStatusCatalog.COMPLETED, "6172839", "Lockdown B usd");
        bUsd.setEditorCurrency("USD");
        bUsd.setEditorAmount(new BigDecimal("4321.75"));
        bUsd = taskRepository.save(bUsd);
        TaskStaffNotifier.Notice forBUsd = taskStatusNotices.completed(bUsd, a.ws().getName(), a.owner().getId(), null).get(0);
        assertTrue(forBUsd.body().endsWith(" Your wage for this task: 4,321.75 USD."), forBUsd.body());
        notice(forBUsd);

        JsonNode asSupervisor = logEntries(a, a.supervisor());
        JsonNode bEntry = entryFor(asSupervisor, a.bDone().getId());
        String bBody = bEntry.get("body").asString();
        assertFalse(bBody.contains("Your wage"), bBody);
        assertTrue(bBody.contains("was approved as Completed.") && bBody.endsWith(" Note: Nice cut"), bBody);
        String usdBody = entryFor(asSupervisor, bUsd.getId()).get("body").asString();
        assertFalse(usdBody.contains("Your wage") || usdBody.contains("4,321.75") || usdBody.contains("USD"), usdBody);
        assertTrue(usdBody.endsWith("was approved as Completed."), usdBody);
        assertNoPay(asSupervisor.toString(), othersOf(a, a.supervisor()));
        assertNoPay(asSupervisor.toString(), "6172839");
        assertTrue(entryFor(asSupervisor, a.supOwn().getId()).get("body").asString()
                .contains("Your wage for this task: 4.567.891 đ."), "the reader's own wage stays");

        JsonNode asOwner = logEntries(a, a.owner());
        assertTrue(entryFor(asOwner, a.bDone().getId()).get("body").asString()
                .contains("Your wage for this task: 7.654.322 đ."), "a money reader keeps it");
        assertTrue(entryFor(asOwner, bUsd.getId()).get("body").asString()
                .contains("Your wage for this task: 4,321.75 USD."), "a money reader keeps it (USD)");

        User moneySupervisor = user("sal_notice_money");
        join(a.ws(), moneySupervisor, WorkspaceRole.ADMIN);
        profileRole(a.profile(), moneySupervisor, ProfileRole.USER);
        TestAccess.grant(jdbc, a.ws().getId(), moneySupervisor.getId(), "VIEW_MONEY");
        assertTrue(entryFor(logEntries(a, moneySupervisor), a.bDone().getId()).get("body").asString()
                .contains("Your wage for this task: 7.654.322 đ."), "Money granted by the Owner: shown");

        assertCode(mockMvc.perform(get(a.wsPath() + "/notification-log").header("Authorization", bearer(a.editorA())))
                .andReturn(), 403, 1103);
    }

    // ============================================================================================== fixture

    /**
     * One board with an OPEN period. Owner = board OWNER + agency OWNER (VIEW_MONEY whole board by role). Supervisor = board
     * ADMIN, agency USER, no grant (VIEW_MONEY OFF by role default). Editors A and B = MEMBER. Stranger = no membership.
     */
    private Agency agency(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        User owner = user(tag + "_owner");
        join(ws, owner, WorkspaceRole.OWNER);
        profileRole(profile, owner, ProfileRole.OWNER);
        User supervisor = user(tag + "_sup");
        join(ws, supervisor, WorkspaceRole.ADMIN);
        profileRole(profile, supervisor, ProfileRole.USER);
        User editorA = user(tag + "_ea");
        join(ws, editorA, WorkspaceRole.MEMBER);
        profileRole(profile, editorA, ProfileRole.USER);
        User editorB = user(tag + "_eb");
        join(ws, editorB, WorkspaceRole.MEMBER);
        profileRole(profile, editorB, ProfileRole.USER);
        User stranger = user(tag + "_x");
        PayrollPeriod october = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("October " + UUID.randomUUID()).status(PayrollPeriodStatus.OPEN).build());

        Agency shell = new Agency(profile, ws, october, owner, supervisor, editorA, editorB, stranger,
                null, null, null, null, null, null, null, null);
        Task aPending = task(shell, october, editorA, TaskStatusCatalog.IN_PROGRESS, A_PENDING, "Lockdown A pending");
        Task aOverdue = task(shell, october, editorA, TaskStatusCatalog.OVERDUE, A_OVERDUE, "Lockdown A overdue");
        Task aDone = task(shell, october, editorA, TaskStatusCatalog.COMPLETED, A_DONE, "Lockdown A done");
        Task bPending = task(shell, october, editorB, TaskStatusCatalog.IN_PROGRESS, B_PENDING, "Lockdown B pending");
        Task bOverdue = task(shell, october, editorB, TaskStatusCatalog.OVERDUE, B_OVERDUE, "Lockdown B overdue");
        Task bDone = task(shell, october, editorB, TaskStatusCatalog.COMPLETED, B_DONE, "Lockdown B done");
        Task supOwn = task(shell, october, supervisor, TaskStatusCatalog.IN_PROGRESS, SUP_OWN, "Lockdown supervisor own");
        Task pool = task(shell, october, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, POOL, "Lockdown pool");
        return new Agency(profile, ws, october, owner, supervisor, editorA, editorB, stranger, aPending, aOverdue, aDone,
                bPending, bOverdue, bDone, supOwn, pool);
    }

    private User user(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").displayName(name)
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    /** Membership WITHOUT any access grant: the role defaults of tenant::access apply (no TestAccess presets). */
    private void join(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private void profileRole(Profile profile, User user, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(role).build());
    }

    private Task task(Agency a, PayrollPeriod period, User assignee, String status, String pay, String title) {
        return taskRepository.save(Task.builder().title(title + " " + UUID.randomUUID().toString().substring(0, 6))
                .workspaceId(a.ws().getId()).profileId(a.profile().getId()).payrollPeriodId(period.getId())
                .assigneeId(assignee != null ? assignee.getId() : null).status(status)
                .value(new BigDecimal(pay)).wageVND(new BigDecimal(pay))
                .jobPriceUSD(new BigDecimal(JOB_PRICE_USD)).profitVND(new BigDecimal(PROFIT_VND))
                .clientPrice(new BigDecimal(CLIENT_PRICE))
                .deadline(LocalDateTime.now().plusDays(3))
                .isArchived(false).version(0).build());
    }

    private PayrollPeriod period(Agency a, String name, PayrollPeriodStatus status) {
        return payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(a.ws().getId()).profileId(a.profile().getId())
                .name(name).status(status).lockedAt(status.isLockedOrClosed() ? LocalDateTime.now() : null).build());
    }

    /** A Completed task of {@code period} and its snapshot row, as the Lock writes it. */
    private Task snapshotTask(Agency a, PayrollPeriod period, User assignee, String pay, String brand, String project) {
        Task task = task(a, period, assignee, TaskStatusCatalog.COMPLETED, pay, "Snapshot");
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId())
                .workspaceId(a.ws().getId()).kind(PayrollPeriodItemKind.TASK).taskId(task.getId())
                .assigneeId(assignee.getId()).valueVnd(new BigDecimal(pay)).title(task.getTitle()).brandName(brand)
                .projectName(project).clientName(project).completedAt(LocalDateTime.now()).build());
        return task;
    }

    private void adjustment(Agency a, PayrollPeriod period, User assignee, String amount, String reason) {
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId())
                .workspaceId(a.ws().getId()).kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(assignee.getId())
                .valueVnd(new BigDecimal(amount)).reason(reason).build());
    }

    private void paid(Agency a, PayrollPeriod period, User user, String amount) {
        payrollRepository.save(Payroll.builder().userId(user.getId()).workspaceId(a.ws().getId())
                .payrollPeriodId(period.getId()).month(9).year(2026).baseSalary(new BigDecimal(amount))
                .bonus(BigDecimal.ZERO).totalAmount(new BigDecimal(amount)).status(Payroll.STATUS_PAID)
                .paidAt(LocalDateTime.now()).build());
    }

    private void notice(TaskStaffNotifier.Notice notice) {
        notificationRepository.save(Notification.builder().userId(notice.userId()).type(notice.type()).title(notice.title())
                .body(notice.body()).taskId(notice.taskId()).actorId(notice.actorId()).build());
    }

    private JsonNode logEntries(Agency a, User caller) throws Exception {
        // A cursor far ahead: the page starts at the newest entry whatever the server clock says.
        return data(mockMvc.perform(get(a.wsPath() + "/notification-log?before=2099-01-01T00:00:00")
                .header("Authorization", bearer(caller))).andReturn(), 200).get("entries");
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asString();
    }

    private static JsonNode entryFor(JsonNode entries, String taskId) {
        for (JsonNode entry : entries) {
            if (taskId.equals(text(entry.get("taskId")))) {
                return entry;
            }
        }
        throw new AssertionError("no log entry for task " + taskId + ": " + entries);
    }

    // ============================================================================================== assertions

    /** Every pay figure of the fixture (for callers who may see none of them). */
    private static String[] everyAmount() {
        return new String[]{A_PENDING, A_OVERDUE, A_DONE, B_PENDING, B_OVERDUE, B_DONE, SUP_OWN, POOL, JOB_PRICE_USD, PROFIT_VND,
                CLIENT_PRICE, TOTAL_DONE, TOTAL_PENDING, TOTAL_OVERDUE};
    }

    /** The figures that are not {@code caller}'s own pay. */
    private static String[] othersOf(Agency a, User caller) {
        List<String> others = new ArrayList<>(List.of(everyAmount()));
        if (caller == a.editorA()) {
            others.removeAll(List.of(A_PENDING, A_OVERDUE, A_DONE));
        } else if (caller == a.supervisor()) {
            others.remove(SUP_OWN);
        }
        return others.toArray(String[]::new);
    }

    /** No figure in {@code body}, neither as a JSON number's digits nor grouped the way a notice prints it. */
    private static void assertNoPay(String body, String... amounts) {
        for (String amount : amounts) {
            assertFalse(body.contains(amount), "leaked " + amount + ": " + body);
            String grouped = String.format(Locale.ENGLISH, "%,d", Long.parseLong(amount));
            assertFalse(body.contains(grouped), "leaked " + grouped + ": " + body);
        }
    }

    private static Map<String, List<JsonNode>> byBucket(JsonNode response) {
        Map<String, List<JsonNode>> out = new HashMap<>();
        for (String bucket : List.of("IN_PROGRESS", "NOT_COUNTED_OVERDUE", "APPROVED")) {
            out.put(bucket, new ArrayList<>());
        }
        for (JsonNode item : response.get("items")) {
            out.get(item.get("bucket").asString()).add(item);
        }
        return out;
    }

    private static List<String> taskIds(List<JsonNode> items) {
        return items.stream().map(item -> item.get("taskId").asString()).toList();
    }

    private static BigDecimal sum(List<JsonNode> items) {
        return items.stream().map(item -> item.get("valueVnd").decimalValue()).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertNotNull(node);
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()), expected + " vs " + node);
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, Object payload) throws Exception {
        return builder.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(payload));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    private JsonNode data(MvcResult result, int status) throws Exception {
        assertEquals(status, result.getResponse().getStatus(), body(result));
        return objectMapper.readTree(body(result)).get("data");
    }

    private void assertCode(MvcResult result, int httpStatus, int code) throws Exception {
        assertEquals(httpStatus, result.getResponse().getStatus(), body(result));
        assertTrue(body(result).contains("\"code\":" + code), "expected " + code + ": " + body(result));
    }
}
