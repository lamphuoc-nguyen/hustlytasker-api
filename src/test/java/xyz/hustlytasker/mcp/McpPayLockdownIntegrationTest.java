package xyz.hustlytasker.mcp;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.support.AbstractMcpIntegrationTest;
import xyz.hustlytasker.support.TestAccess;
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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BE-SAL (owner decision D2, plan §9.1 item 8): the MCP tools answer with the app's services, so they must carry exactly the
 * app's masking — an Editor and a Supervisor without Money (not an agency admin) never get another person's pay, a client
 * figure or a board total from any read tool. Every response is scanned for the figures that are not the caller's own.
 */
class McpPayLockdownIntegrationTest extends AbstractMcpIntegrationTest {

    static final String A_PENDING = "1234567";
    static final String A_DONE = "3456789";
    static final String B_PENDING = "9876543";
    static final String B_DONE = "7654322";
    static final String SUP_OWN = "4567891";
    static final String POOL = "5678912";
    static final String JOB_PRICE_USD = "8123457";
    static final String PROFIT_VND = "8234567";
    static final String CLIENT_PRICE = "8345671";
    static final String TOTAL_DONE = "11111111";
    static final String TOTAL_PENDING = "15679001";

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired McpAccessTokenRepository tokenRepository;

    Profile profile;
    Workspace ws;
    User supervisor;
    User editorA;
    User editorB;
    Task aDone;
    Task bDone;
    Task supOwn;
    String supervisorToken;
    String editorToken;

    @BeforeEach
    void seed() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        profile = profileRepository.save(Profile.builder().name("mcp_pay_" + tag).build());
        ws = workspaceRepository.save(Workspace.builder().name("mcp_pay_ws_" + tag).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        member("mcp_pay_owner_" + tag, WorkspaceRole.OWNER, ProfileRole.OWNER);
        supervisor = member("mcp_pay_sup_" + tag, WorkspaceRole.ADMIN, ProfileRole.USER);
        editorA = member("mcp_pay_ea_" + tag, WorkspaceRole.MEMBER, ProfileRole.USER);
        editorB = member("mcp_pay_eb_" + tag, WorkspaceRole.MEMBER, ProfileRole.USER);
        // Analytics over the whole board (a view, not money): the report tools then list other people, to be masked.
        TestAccess.grant(jdbc, ws.getId(), supervisor.getId(), "VIEW_ANALYTICS");
        PayrollPeriod october = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("October " + tag).status(PayrollPeriodStatus.OPEN).build());

        task(october, editorA, TaskStatusCatalog.IN_PROGRESS, A_PENDING);
        aDone = task(october, editorA, TaskStatusCatalog.COMPLETED, A_DONE);
        task(october, editorB, TaskStatusCatalog.IN_PROGRESS, B_PENDING);
        bDone = task(october, editorB, TaskStatusCatalog.COMPLETED, B_DONE);
        supOwn = task(october, supervisor, TaskStatusCatalog.IN_PROGRESS, SUP_OWN);
        task(october, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, POOL);

        supervisorToken = token(supervisor);
        editorToken = token(editorA);
    }

    @Test
    void everyReadTool_carriesNoOtherPersonsPay_forTheSupervisorWithoutMoney() throws Exception {
        String[] others = {A_PENDING, A_DONE, B_PENDING, B_DONE, POOL, JOB_PRICE_USD, PROFIT_VND, CLIENT_PRICE, TOTAL_DONE,
                TOTAL_PENDING};
        for (String body : readEverything(supervisorToken)) {
            assertNoPay(body, others);
        }

        // The Supervisor's list holds every task of the board: other people's rows without pay, their own with it.
        String list = call(supervisorToken, "list_tasks", Map.of("workspaceId", ws.getId(), "size", 50));
        List<Map<String, Object>> items = JsonPath.read(list, "$.result.structuredContent.items");
        assertTrue(items.size() >= 6, list);
        for (Map<String, Object> item : items) {
            boolean own = supervisor.getId().equals(item.get("assigneeId"));
            assertEquals(own, item.get("wageVND") != null, item.toString());
            if (!own) {
                assertNull(item.get("editorAmount"), item.toString());
            }
            assertNull(item.get("jobPriceUSD"), item.toString());
        }
        Map<String, Object> other = structured(call(supervisorToken, "get_task", Map.of("taskId", bDone.getId())));
        assertEquals(bDone.getId(), other.get("id"));
        for (String field : List.of("value", "wageVND", "editorAmount", "jobPriceUSD", "profitVND", "clientPrice", "exchangeRate")) {
            assertNull(other.get(field), field + " " + other);
        }
    }

    @Test
    void everyReadTool_carriesNoOtherPersonsPay_forTheEditor() throws Exception {
        String[] others = {B_PENDING, B_DONE, SUP_OWN, POOL, JOB_PRICE_USD, PROFIT_VND, CLIENT_PRICE, TOTAL_DONE, TOTAL_PENDING};
        for (String body : readEverything(editorToken)) {
            assertNoPay(body, others);
        }
        // Their own task's pay stays theirs.
        String mine = call(editorToken, "get_task", Map.of("taskId", aDone.getId()));
        assertTrue(mine.contains(A_DONE), mine);
    }

    @Test
    void listPayrollPeriods_namesAndStatusesOnly() throws Exception {
        String body = call(editorToken, "list_payroll_periods", Map.of("workspaceId", ws.getId()));
        List<Map<String, Object>> items = JsonPath.read(body, "$.result.structuredContent.items");
        assertEquals(1, items.size(), body);
        assertEquals(Set.of("id", "name", "status", "isDefault"), items.get(0).keySet());
    }

    /** Every read tool that takes this board (and the other person's task), as {@code token}'s owner. */
    private List<String> readEverything(String token) throws Exception {
        List<String> bodies = new ArrayList<>();
        bodies.add(call(token, "list_tasks", Map.of("workspaceId", ws.getId(), "size", 50)));
        bodies.add(call(token, "search_tasks", Map.of("workspaceId", ws.getId(), "query", "Payscan")));
        bodies.add(call(token, "get_task", Map.of("taskId", bDone.getId())));
        bodies.add(call(token, "get_task", Map.of("taskId", supOwn.getId())));
        bodies.add(call(token, "list_marketplace_tasks", Map.of("workspaceId", ws.getId())));
        bodies.add(call(token, "list_payroll_periods", Map.of("workspaceId", ws.getId())));
        bodies.add(call(token, "get_leaderboard", Map.of("workspaceId", ws.getId(), "periodId", "all")));
        bodies.add(call(token, "get_production_analytics", Map.of("workspaceId", ws.getId(), "periodId", "all")));
        bodies.add(call(token, "get_my_performance", Map.of("workspaceId", ws.getId(), "periodId", "all")));
        return bodies;
    }

    // ============================================================================================== helpers

    private User member(String name, WorkspaceRole role, ProfileRole profileRole) {
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com").displayName(name)
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        // No access preset: the role defaults (VIEW_MONEY OFF for Supervisors and Editors).
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(profileRole)
                .build());
        return user;
    }

    private Task task(PayrollPeriod period, User assignee, String status, String pay) {
        return taskRepository.save(Task.builder().title("Payscan " + UUID.randomUUID().toString().substring(0, 6))
                .workspaceId(ws.getId()).profileId(profile.getId()).payrollPeriodId(period.getId())
                .assigneeId(assignee != null ? assignee.getId() : null).status(status)
                .value(new BigDecimal(pay)).wageVND(new BigDecimal(pay))
                .jobPriceUSD(new BigDecimal(JOB_PRICE_USD)).profitVND(new BigDecimal(PROFIT_VND))
                .clientPrice(new BigDecimal(CLIENT_PRICE)).isArchived(false).version(0).build());
    }

    private String token(User user) {
        String token = McpTokens.generate();
        tokenRepository.save(McpAccessToken.builder().userId(user.getId()).profileId(profile.getId()).name("pay")
                .tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(McpTokenScope.READ)
                .sessionVersion(user.getSessionVersion()).createdAt(LocalDateTime.now().minusMinutes(1))
                .expiresAt(LocalDateTime.now().plusDays(90)).build());
        return token;
    }

    private String call(String token, String tool, Map<String, Object> arguments) throws Exception {
        Map<String, Object> request = Map.of("jsonrpc", "2.0", "id", 7, "method", "tools/call",
                "params", Map.of("name", tool, "arguments", arguments));
        return mockMvc.perform(post("/api/mcp").header("Authorization", "Bearer " + token)
                        .content(jsonMapper.writeValueAsString(request)).contentType(MediaType.APPLICATION_JSON)
                        .header("Accept", "application/json, text/event-stream"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> structured(String body) {
        Map<String, Object> root = jsonMapper.readValue(body, Map.class);
        Map<String, Object> result = (Map<String, Object>) root.get("result");
        assertEquals(Boolean.FALSE, result.get("isError"), body);
        return (Map<String, Object>) result.get("structuredContent");
    }

    private static void assertNoPay(String body, String... amounts) {
        for (String amount : amounts) {
            assertFalse(body.contains(amount), "leaked " + amount + ": " + body);
            assertFalse(body.contains(String.format(Locale.ENGLISH, "%,d", Long.parseLong(amount))), "leaked " + amount);
        }
    }
}
