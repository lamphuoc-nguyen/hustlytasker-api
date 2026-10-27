package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.support.AbstractFxIntegrationTest;
import xyz.hustlytasker.support.TestAccess;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Bulk-create currency, over HTTP and through the database: "Create several tasks" may price a task in the client's own
 * currency and pay the editor in theirs ({@code clientCurrency}/{@code clientPrice}/{@code editorCurrency}/{@code editorAmount}
 * on {@code POST /workspaces/{ws}/tasks} and every row of {@code /tasks/batch}). A task created that way holds exactly what a
 * task created without a price and then priced in the Pricing cell ({@code PATCH /tasks/{id}/pricing}) holds — every money
 * column, and so what payroll counts and the Lock snapshot keeps. Old bodies ({@code jobPriceUSD}/{@code wageVND}) store
 * dollars and dong as before; old and new fields together are refused; who may create is unchanged.
 */
class TaskCreateCurrencyIntegrationTest extends AbstractFxIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;

    @BeforeEach
    void rates() {
        when(fx.current()).thenReturn(new FxRates(Map.of(
                BillingCurrency.USD, new BigDecimal("26000"),
                BillingCurrency.EUR, new BigDecimal("28000"),
                BillingCurrency.AUD, new BigDecimal("17000")), Instant.now(), true));
        // The dollar/dong path reads the USD rate through this shortcut (a mock does not run the interface's default body).
        when(fx.usdToVnd()).thenReturn(new BigDecimal("26000"));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Same as the Pricing cell
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aTaskCreatedWithCurrenciesHoldsWhatThePricingCellWritesAndPayrollCountsTheSame() throws Exception {
        Ws ws = newWorkspace("cur_cell");

        // Created with the price: 100 EUR from the client, 40 USD to the editor.
        Map<String, Object> body = titled("Priced at create");
        body.put("assigneeId", ws.editor().getId());
        body.putAll(eurUsd());
        String created = create(ws.admin(), ws, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clientCurrency").value("EUR"))
                .andExpect(jsonPath("$.data.editorCurrency").value("USD"))
                .andReturn().getResponse().getContentAsString();
        String atCreate = JsonPath.read(created, "$.data.id");

        // Created without a price, then priced in the cell with the same agreement.
        Map<String, Object> plain = titled("Priced in the cell");
        plain.put("assigneeId", ws.editor2().getId());
        String later = JsonPath.read(create(ws.admin(), ws, plain).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.id");
        Map<String, Object> pricing = new LinkedHashMap<>(eurUsd());
        pricing.put("version", reload(later).getVersion());
        mockMvc.perform(patch("/api/v1/tasks/" + later + "/pricing").with(csrf()).header("Authorization", bearer(ws.admin()))
                        .contentType("application/json").content(objectMapper.writeValueAsString(pricing)))
                .andExpect(status().isOk());

        Task a = reload(atCreate);
        Task b = reload(later);
        assertEquals(money(b), money(a), "every money column equals the cell's");
        assertEquals("EUR", a.getClientCurrency());
        assertMoney("100", a.getClientPrice());
        // 100 EUR × 28000 / 26000 = 107.69 USD
        assertMoney("107.69", a.getJobPriceUSD());
        assertMoney("26000", a.getExchangeRate());
        assertEquals("USD", a.getEditorCurrency());
        assertMoney("40", a.getEditorAmount());
        // 40 USD × 26000 = 1 040 000 đ — value (payroll) and wageVND (profit, the list) alike
        assertMoney("1040000", a.getValue());
        assertMoney("1040000", a.getWageVND());
        // 107.69 × 26000 − 1 040 000
        assertMoney("1759940", a.getProfitVND());
        assertEquals(ws.period().getId(), a.getPayrollPeriodId(), "born in the open period, as before");

        // Payroll: both tasks done — the period's sums and the Lock snapshot read the same pay for both editors.
        for (String id : List.of(atCreate, later)) {
            jdbc.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.COMPLETED, id);
        }
        Map<String, BigDecimal> totals = taskRepository.sumValueByAssigneeIdForStatusesInPeriod(ws.id(),
                        ws.period().getId(), TaskStatusCatalog.SALARY_COMPLETED).stream()
                .collect(Collectors.toMap(TaskRepository.AssigneeRevenueProjection::getAssigneeId,
                        TaskRepository.AssigneeRevenueProjection::getTotalValue));
        assertMoney("1040000", totals.get(ws.editor().getId()));
        assertMoney("1040000", totals.get(ws.editor2().getId()));
        List<TaskRepository.PayrollSnapshotRow> snapshot = taskRepository.findPayrollSnapshotRows(ws.id(),
                ws.period().getId(), TaskStatusCatalog.SALARY_COMPLETED);
        assertEquals(2, snapshot.size());
        for (TaskRepository.PayrollSnapshotRow row : snapshot) {
            assertMoney("1040000", row.getValue());
            assertEquals("USD", row.getEditorCurrency(), "My pay shows the agreed pay in its currency");
            assertMoney("40", row.getEditorAmount());
        }
    }

    @Test
    void aBatchOfTwoStoresTheSameOnBothRowsAsASingleCreate() throws Exception {
        Ws ws = newWorkspace("cur_batch");
        Map<String, Object> first = titled("Row one");
        first.putAll(eurUsd());
        Map<String, Object> second = titled("Row two");
        second.putAll(eurUsd());

        List<String> ids = JsonPath.read(batch(ws.admin(), ws, List.of(first, second), false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(2))
                .andReturn().getResponse().getContentAsString(), "$.data.taskIds");

        Map<String, Object> single = titled("Single");
        single.putAll(eurUsd());
        String one = JsonPath.read(create(ws.admin(), ws, single).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.id");

        assertEquals(2, ids.size());
        Map<String, Object> expected = money(reload(one));
        assertEquals(expected, money(reload(ids.get(0))));
        assertEquals(expected, money(reload(ids.get(1))));
        assertMoney("107.69", reload(ids.get(0)).getJobPriceUSD());
        assertMoney("1040000", reload(ids.get(1)).getValue());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Old clients and the mixed rule
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void anOldBodyWithDollarsAndDongStoresThemAsBefore() throws Exception {
        Ws ws = newWorkspace("cur_old");
        Map<String, Object> body = titled("Old client");
        body.put("jobPriceUSD", new BigDecimal("120"));
        body.put("wageVND", new BigDecimal("900000"));
        String id = JsonPath.read(create(ws.admin(), ws, body).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.id");
        Map<String, Object> row = titled("Old row");
        row.put("jobPriceUSD", new BigDecimal("120"));
        row.put("wageVND", new BigDecimal("900000"));
        List<String> ids = JsonPath.read(batch(ws.admin(), ws, List.of(row), false).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.taskIds");

        for (String taskId : List.of(id, ids.get(0))) {
            Task t = reload(taskId);
            assertEquals("USD", t.getClientCurrency());
            assertMoney("120", t.getClientPrice());
            assertMoney("120", t.getJobPriceUSD());
            assertMoney("26000", t.getExchangeRate());
            assertEquals("VND", t.getEditorCurrency());
            assertMoney("900000", t.getEditorAmount());
            assertMoney("900000", t.getValue());
            assertMoney("900000", t.getWageVND());
            assertMoney("2220000", t.getProfitVND());
        }
    }

    @Test
    void oldAndNewFieldsTogetherAreRefusedAndNothingIsWritten() throws Exception {
        Ws ws = newWorkspace("cur_mixed");
        Map<String, Object> mixed = titled("Mixed");
        mixed.putAll(eurUsd());
        mixed.put("jobPriceUSD", new BigDecimal("120"));

        create(ws.admin(), ws, mixed)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        Map<String, Object> good = titled("Good");
        good.putAll(eurUsd());
        Map<String, Object> bad = titled("Bad");
        bad.put("editorCurrency", "USD");
        bad.put("wageVND", new BigDecimal("900000"));
        batch(ws.admin(), ws, List.of(good, bad), false)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_BATCH_ROW_INVALID.getCode()));
        assertEquals(0, tasksIn(ws), "nothing written — the valid first row included");

        String skipped = batch(ws.admin(), ws, List.of(good, bad), true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.skipped[0].rowIndex").value(1))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(((String) JsonPath.read(skipped, "$.data.skipped[0].reason")).contains("không gửi cả hai"));
        assertEquals(1, tasksIn(ws));
    }

    @Test
    void aCurrencyNobodyBillsInIs1511OnBothPathsAndBadAmountsAre400() throws Exception {
        Ws ws = newWorkspace("cur_unknown");
        Map<String, Object> single = titled("Yen");
        single.put("clientCurrency", "JPY");
        single.put("clientPrice", new BigDecimal("100"));
        create(ws.admin(), ws, single)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1511));

        Map<String, Object> good = titled("Good");
        good.putAll(eurUsd());
        Map<String, Object> bad = titled("Bad");
        bad.put("editorCurrency", "BTC");
        batch(ws.admin(), ws, List.of(good, bad), false)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1511));

        Map<String, Object> negative = titled("Negative");
        negative.put("clientCurrency", "EUR");
        negative.put("clientPrice", new BigDecimal("-1"));
        create(ws.admin(), ws, negative)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.clientPrice").exists());
        Map<String, Object> precise = titled("Precise");
        precise.put("editorCurrency", "USD");
        precise.put("editorAmount", new BigDecimal("40.125"));
        create(ws.admin(), ws, precise)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.editorAmount").exists());
        assertEquals(0, tasksIn(ws));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Who may create — unchanged
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * No gate added or removed (SPEC §3.5): a workspace admin without Money access may create a priced task exactly as they
     * could with jobPriceUSD/wageVND, and the answer hides every figure from them, as before. An editor (MEMBER) is refused.
     */
    @Test
    void anAdminWithoutMoneyAccessCreatesAsBeforeAndSeesNoFiguresAndAMemberIsRefused() throws Exception {
        Ws ws = newWorkspace("cur_perm");
        User supervisor = newMember(ws, "cur_perm_admin", WorkspaceRole.ADMIN); // no VIEW_MONEY grant

        Map<String, Object> priced = titled("Supervisor priced");
        priced.putAll(eurUsd());
        String body = create(supervisor, ws, priced)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.jobPriceUSD").doesNotExist())
                .andExpect(jsonPath("$.data.clientPrice").doesNotExist())
                .andExpect(jsonPath("$.data.exchangeRate").doesNotExist())
                .andExpect(jsonPath("$.data.profitVND").doesNotExist())
                .andExpect(jsonPath("$.data.value").doesNotExist())
                .andExpect(jsonPath("$.data.wageVND").doesNotExist())
                .andExpect(jsonPath("$.data.editorAmount").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        Task stored = reload(JsonPath.read(body, "$.data.id"));
        assertMoney("107.69", stored.getJobPriceUSD());
        assertMoney("1040000", stored.getValue());

        Map<String, Object> old = titled("Supervisor old");
        old.put("jobPriceUSD", new BigDecimal("120"));
        create(supervisor, ws, old)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.jobPriceUSD").doesNotExist());

        long before = tasksIn(ws);
        Map<String, Object> byEditor = titled("Editor priced");
        byEditor.putAll(eurUsd());
        create(ws.editor(), ws, byEditor)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
        batch(ws.editor(), ws, List.of(byEditor), false)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
        assertEquals(before, tasksIn(ws), "nothing written by an editor");
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------------------------

    /** The bulk dialog's currency pricing: 100 EUR from the client, 40 USD to the editor. */
    private static Map<String, Object> eurUsd() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("clientCurrency", "EUR");
        m.put("clientPrice", new BigDecimal("100"));
        m.put("editorCurrency", "USD");
        m.put("editorAmount", new BigDecimal("40"));
        return m;
    }

    private static Map<String, Object> titled(String title) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title + " " + UUID.randomUUID());
        return m;
    }

    /** Every money column a create or the Pricing cell writes, by name, compared by amount (100 = 100.00). */
    private static Map<String, Object> money(Task t) {
        Map<String, Function<Task, Object>> read = new LinkedHashMap<>();
        read.put("clientCurrency", Task::getClientCurrency);
        read.put("clientPrice", Task::getClientPrice);
        read.put("jobPriceUSD", Task::getJobPriceUSD);
        read.put("exchangeRate", Task::getExchangeRate);
        read.put("editorCurrency", Task::getEditorCurrency);
        read.put("editorAmount", Task::getEditorAmount);
        read.put("value", Task::getValue);
        read.put("wageVND", Task::getWageVND);
        read.put("profitVND", Task::getProfitVND);
        Map<String, Object> out = new LinkedHashMap<>();
        read.forEach((name, getter) -> {
            Object v = getter.apply(t);
            out.put(name, v instanceof BigDecimal d ? d.stripTrailingZeros().toPlainString() : v);
        });
        return out;
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertTrue(actual != null && new BigDecimal(expected).compareTo(actual) == 0,
                "expected " + expected + " but was " + actual);
    }

    record Ws(Profile profile, Workspace workspace, User admin, User editor, User editor2, PayrollPeriod period) {
        String id() {
            return workspace.getId();
        }
    }

    private Ws newWorkspace(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser(tag + "_admin");
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        TestAccess.grant(jdbc, workspace.getId(), admin.getId(), "VIEW_MONEY");
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(workspace.getId())
                .profileId(profile.getId()).name(tag + " period").status(PayrollPeriodStatus.OPEN).build());
        Ws partial = new Ws(profile, workspace, admin, null, null, period);
        User editor = newMember(partial, tag + "_editor", WorkspaceRole.MEMBER);
        User editor2 = newMember(partial, tag + "_editor2", WorkspaceRole.MEMBER);
        return new Ws(profile, workspace, admin, editor, editor2, period);
    }

    private User newMember(Ws ws, String tag, WorkspaceRole role) {
        User user = newUser(tag);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.id()).role(role).build());
        return user;
    }

    private User newUser(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private long tasksIn(Ws ws) {
        return taskRepository.findAll().stream().filter(t -> ws.id().equals(t.getWorkspaceId())).count();
    }

    private Task reload(String taskId) {
        return taskRepository.findById(taskId).orElseThrow();
    }

    private ResultActions create(User caller, Ws ws, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.id() + "/tasks").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions batch(User caller, Ws ws, List<Map<String, Object>> rows, boolean skipInvalid) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rows", rows);
        body.put("skipInvalid", skipInvalid);
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.id() + "/tasks/batch").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
