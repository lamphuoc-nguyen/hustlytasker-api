package xyz.hustlytasker.mcp;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.util.McpTokens;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BG7 D — tool đọc của {@code /api/mcp}: mỗi tool một ca chạy đúng, che tiền như app (B5), rào profile qua MỌI tool nhận id
 * (D-BG7-6, BG7-F1), trần phân trang (D-BG7-7), lỗi validation/quyền là tool error có mã (D-BG7-8), {@code %}/{@code _} trong
 * search là chữ thường. Chỉ nói JSON-RPC qua HTTP ⇒ lượt đỏ chạy được trên main cũ (tool chưa có ⇒ lỗi "unknown tool").
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class McpReadToolsIntegrationTest {

    static final List<String> READ_TOOLS = List.of("whoami", "list_my_workspaces", "list_tasks", "search_tasks", "get_task",
            "get_task_activity", "list_members", "list_marketplace_tasks", "list_task_statuses", "get_my_performance",
            "get_leaderboard", "get_production_analytics", "list_payroll_periods");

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
        registry.add("app.mcp.calls-per-minute", () -> 1000);
    }

    @MockitoBean JavaMailSender javaMailSender;

    @Autowired private org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired McpAccessTokenRepository tokenRepository;

    /**
     * Profile A: {@code wsA} (admin + member, marketplace mở), {@code wsA2} (member KHÔNG ở trong). Profile B: {@code wsB}, và
     * member CŨNG là thành viên ở đó — nên service Java sẽ cho member đọc {@code wsB}/{@code taskB}; chỉ rào profile chặn được
     * token của A (BG7-F1).
     */
    Profile profileA;
    Profile profileB;
    Workspace wsA;
    Workspace wsA2;
    Workspace wsB;
    User admin;
    User member;
    String adminToken;
    String memberToken;
    String memberReadToken;
    String memberTokenB;
    Task mine;
    Task open;
    Task percent;
    Task plain;
    Task taskB;

    @BeforeEach
    void seed() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        profileA = profileRepository.save(Profile.builder().name("d_pa_" + tag).build());
        profileB = profileRepository.save(Profile.builder().name("d_pb_" + tag).build());
        wsA = workspace(profileA, "d_wsA_" + tag, true);
        wsA2 = workspace(profileA, "d_wsA2_" + tag, true);
        wsB = workspace(profileB, "d_wsB_" + tag, true);
        admin = user("d_adm_" + tag, "Admin " + tag);
        member = user("d_mem_" + tag, "Member " + tag);
        grant(admin, profileA, ProfileRole.ADMIN);
        grant(member, profileA, ProfileRole.USER);
        grant(member, profileB, ProfileRole.USER);
        join(admin, wsA, WorkspaceRole.ADMIN);
        join(admin, wsA2, WorkspaceRole.ADMIN);
        join(member, wsA, WorkspaceRole.MEMBER);
        join(member, wsB, WorkspaceRole.MEMBER);
        adminToken = token(admin, profileA, McpTokenScope.READ_WRITE);
        memberToken = token(member, profileA, McpTokenScope.READ_WRITE);
        memberReadToken = token(member, profileA, McpTokenScope.READ);
        memberTokenB = token(member, profileB, McpTokenScope.READ);

        mine = task(wsA, member.getId(), TaskStatusCatalog.IN_PROGRESS, "Mine video " + tag);
        open = task(wsA, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, "Open video " + tag);
        percent = task(wsA, admin.getId(), TaskStatusCatalog.IN_PROGRESS, "Sale 50%_off " + tag);
        plain = task(wsA, admin.getId(), TaskStatusCatalog.IN_PROGRESS, "Sale 500 off " + tag);
        taskB = task(wsB, member.getId(), TaskStatusCatalog.IN_PROGRESS, "Other profile " + tag);
    }

    // ---- tools/list ------------------------------------------------------------------------------------------

    @Test
    void everyReadToolIsListedReadOnlyEvenForAReadToken() throws Exception {
        for (String token : List.of(memberToken, memberReadToken)) {
            String body = rpc(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
            List<String> names = JsonPath.read(body, "$.result.tools[*].name");
            assertTrue(names.containsAll(READ_TOOLS), names.toString());
            for (String tool : READ_TOOLS) {
                assertEquals(List.of(true), JsonPath.read(body, "$.result.tools[?(@.name == '" + tool + "')].annotations.readOnlyHint"), tool);
                assertEquals(List.of(false), JsonPath.read(body, "$.result.tools[?(@.name == '" + tool + "')].annotations.openWorldHint"), tool);
            }
        }
    }

    // ---- mỗi tool một ca ---------------------------------------------------------------------------------------

    @Test
    void listMyWorkspacesReturnsOnlyMyWorkspacesInTheTokenProfileWithMyRole() throws Exception {
        Map<String, Object> result = ok(memberToken, "list_my_workspaces", Map.of());
        List<Map<String, Object>> items = items(result);
        assertEquals(List.of(wsA.getId()), items.stream().map(i -> i.get("id")).toList(), "không wsA2 (không là thành viên), không wsB (profile khác)");
        assertEquals("MEMBER", items.get(0).get("myRole"));
        assertEquals(true, items.get(0).get("marketplaceOpen"));

        List<Map<String, Object>> adminItems = items(ok(adminToken, "list_my_workspaces", Map.of()));
        assertEquals(Set.of(wsA.getId(), wsA2.getId()), new HashSet<>(adminItems.stream().map(i -> i.get("id")).toList()));
        assertTrue(adminItems.stream().allMatch(i -> "ADMIN".equals(i.get("myRole"))), adminItems.toString());
    }

    @Test
    void listTasksFiltersByAssigneeAndHidesMoneyFromAMember() throws Exception {
        List<Map<String, Object>> mineOnly = items(ok(memberToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "assignee", "me")));
        assertEquals(List.of(mine.getId()), ids(mineOnly));
        assertNull(mineOnly.get(0).get("jobPriceUSD"));
        assertNull(mineOnly.get(0).get("profitVND"));

        // Editor scope: a member's list is their own tasks — another assignee (or the pool) asked for is ignored, and a
        // status filter only narrows their own.
        assertEquals(List.of(mine.getId()), ids(items(ok(memberToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "assignee", "UNASSIGNED")))));
        assertEquals(List.of(mine.getId()), ids(items(ok(memberToken, "list_tasks",
                Map.of("workspaceId", wsA.getId(), "assignee", admin.getId())))));
        assertTrue(items(ok(memberToken, "list_tasks",
                Map.of("workspaceId", wsA.getId(), "status", TaskStatusCatalog.WAITING_FOR_ASSIGN))).isEmpty());
        // The assignee and status filters themselves, through an admin (no scope applies).
        assertEquals(List.of(open.getId()), ids(items(ok(adminToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "assignee", "UNASSIGNED")))));
        assertEquals(Set.of(percent.getId(), plain.getId()), new HashSet<>(ids(items(ok(adminToken, "list_tasks",
                Map.of("workspaceId", wsA.getId(), "assignee", admin.getId()))))));
        assertEquals(Set.of(open.getId()), new HashSet<>(ids(items(ok(adminToken, "list_tasks",
                Map.of("workspaceId", wsA.getId(), "status", TaskStatusCatalog.WAITING_FOR_ASSIGN))))));

        List<Map<String, Object>> asAdmin = items(ok(adminToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "assignee", "me")));
        assertEquals(0, new BigDecimal("120").compareTo(new BigDecimal(asAdmin.get(0).get("jobPriceUSD").toString())));
    }

    @Test
    void listTasksPagesAreCappedAtFifty() throws Exception {
        // Paging over the 4 tasks of wsA needs someone who sees them all — an admin (a member's list is their own task).
        Map<String, Object> page = ok(adminToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "size", 2, "sort", "title", "direction", "asc"));
        assertEquals(2, items(page).size());
        assertEquals(2, page.get("size"));
        assertEquals(true, page.get("hasNext"));
        assertEquals(4, ((Number) page.get("totalElements")).intValue());

        assertEquals(50, ok(memberToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "size", 50)).get("size"));
        toolError(memberToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "size", 51));
        toolError(memberToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "sort", "jobPriceUSD"));
    }

    @Test
    void searchTasksMatchesTheTitleAndTreatsPercentAndUnderscoreAsPlainText() throws Exception {
        // The matching itself, over the admin's tasks — through an admin, who searches the whole workspace.
        assertEquals(List.of(percent.getId()), ids(items(ok(adminToken, "search_tasks", Map.of("workspaceId", wsA.getId(), "query", "50%")))));
        assertEquals(List.of(percent.getId()), ids(items(ok(adminToken, "search_tasks", Map.of("workspaceId", wsA.getId(), "query", "%_OFF")))));
        assertEquals(Set.of(percent.getId(), plain.getId()), new HashSet<>(ids(items(ok(adminToken, "search_tasks",
                Map.of("workspaceId", wsA.getId(), "query", "sale"))))));
        assertTrue(items(ok(adminToken, "search_tasks", Map.of("workspaceId", wsA.getId(), "query", "nothing-like-this"))).isEmpty());
        // Editor scope: a member searches their own tasks only ("Open video" sits in the pool, not with them), without money.
        assertTrue(items(ok(memberToken, "search_tasks", Map.of("workspaceId", wsA.getId(), "query", "sale"))).isEmpty());
        List<Map<String, Object>> video = items(ok(memberToken, "search_tasks", Map.of("workspaceId", wsA.getId(), "query", "video")));
        assertEquals(List.of(mine.getId()), ids(video));
        assertNull(video.get(0).get("jobPriceUSD"));
    }

    @Test
    void getTaskMasksMoneyForAMemberAndShowsTheWageOnlyToItsAssignee() throws Exception {
        Map<String, Object> own = ok(memberToken, "get_task", Map.of("taskId", mine.getId()));
        assertEquals(mine.getId(), own.get("id"));
        assertNotNull(own.get("version"));
        assertNull(own.get("jobPriceUSD"));
        assertNull(own.get("profitVND"));
        assertNotNull(own.get("wageVND"), "người nhận thấy lương của mình");

        // Editor scope: another person's task is the same TASK_NOT_FOUND as a missing one...
        assertEquals(ErrorCode.TASK_NOT_FOUND.getCode(), toolError(memberToken, "get_task", Map.of("taskId", percent.getId())).get("code"));
        // ...so "not the assignee" is a task still in the pool: visible, but its wage is masked.
        Map<String, Object> other = ok(memberToken, "get_task", Map.of("taskId", open.getId()));
        assertNull(other.get("wageVND"), "không phải người nhận ⇒ không thấy lương");
        assertNull(other.get("jobPriceUSD"));

        Map<String, Object> asAdmin = ok(adminToken, "get_task", Map.of("taskId", mine.getId()));
        assertNotNull(asAdmin.get("jobPriceUSD"));
        assertNotNull(asAdmin.get("profitVND"));
    }

    @Test
    void getTaskActivityReturnsTheFeed() throws Exception {
        assertNotNull(ok(memberToken, "get_task_activity", Map.of("taskId", mine.getId())).get("items"));
    }

    @Test
    void listMembersNamesEveryoneOfTheWorkspaceWithoutEmails() throws Exception {
        String body = call(memberToken, "list_members", Map.of("workspaceId", wsA.getId()));
        assertFalse(body.contains("@example.com"), "không trả email");
        List<Map<String, Object>> items = items(structured(body));
        Map<Object, Map<String, Object>> byId = new LinkedHashMap<>();
        items.forEach(i -> byId.put(i.get("userId"), i));
        assertEquals(Set.of(admin.getId(), member.getId()), byId.keySet());
        assertEquals(admin.getUsername(), byId.get(admin.getId()).get("username"));
        assertEquals(admin.getDisplayName(), byId.get(admin.getId()).get("displayName"));
        assertEquals("ADMIN", byId.get(admin.getId()).get("workspaceRole"));
    }

    @Test
    void listMarketplaceTasksShowsTheOpenTaskAndIsEmptyWhenClosed() throws Exception {
        assertEquals(List.of(open.getId()), ids(items(ok(memberToken, "list_marketplace_tasks", Map.of("workspaceId", wsA.getId())))));
        wsA.setMarketplaceOpen(false);
        workspaceRepository.save(wsA);
        assertTrue(items(ok(memberToken, "list_marketplace_tasks", Map.of("workspaceId", wsA.getId()))).isEmpty());
    }

    @Test
    void listTaskStatusesListsTheCatalogAndWhatTheCallerMaySet() throws Exception {
        Map<String, Object> asMember = ok(memberToken, "list_task_statuses", Map.of("workspaceId", wsA.getId()));
        assertEquals("MEMBER", asMember.get("yourRole"));
        List<Map<String, Object>> statuses = castList(asMember.get("statuses"));
        Set<String> expected = new HashSet<>(TaskStatusCatalog.VALID);
        expected.remove(TaskStatusCatalog.ASSIGNED_LEGACY);
        expected.remove(TaskStatusCatalog.CANCELLED_LEGACY);
        assertEquals(expected, new HashSet<>(statuses.stream().map(s -> (String) s.get("status")).toList()));
        assertEquals(expected.size(), statuses.size());
        Map<String, Boolean> canSet = new LinkedHashMap<>();
        statuses.forEach(s -> canSet.put((String) s.get("status"), (Boolean) s.get("youCanSet")));
        assertEquals(true, canSet.get(TaskStatusCatalog.IN_PROGRESS));
        assertEquals(true, canSet.get(TaskStatusCatalog.REVISION));
        assertEquals(false, canSet.get(TaskStatusCatalog.COMPLETED), "terminal");
        assertEquals(false, canSet.get(TaskStatusCatalog.CANCELLED), "terminal");
        assertEquals(false, canSet.get(TaskStatusCatalog.REVIEW_A5), "khách thấy");
        // Spec v2 W4 (R6, V2): the whole client round and closing a feedback round are the admin's — never shown as settable.
        assertEquals(false, canSet.get(TaskStatusCatalog.REVIEW_A6), "R6");
        assertEquals(false, canSet.get(TaskStatusCatalog.REVIEW_A7), "R6");
        assertEquals(false, canSet.get(TaskStatusCatalog.REVIEW_A3), "V2");
        // A4 is Confirm fix done's, from A3 — never a free target for an editor, not even by a detour (W4 review).
        assertEquals(false, canSet.get(TaskStatusCatalog.REVIEW_A4), "V3");
        assertEquals(true, canSet.get(TaskStatusCatalog.REVIEW_A2));
        assertEquals(false, asMember.get("statusLockedForYou"), "T4 off by default");
        Map<String, Object> a2 = statuses.stream().filter(s -> TaskStatusCatalog.REVIEW_A2.equals(s.get("status"))).findFirst().orElseThrow();
        assertTrue(String.valueOf(a2.get("onlyWhen")).contains(TaskStatusCatalog.ASSIGNED), "A2 waits for Start: " + a2);

        List<Map<String, Object>> asAdmin = castList(ok(adminToken, "list_task_statuses", Map.of("workspaceId", wsA.getId())).get("statuses"));
        assertTrue(asAdmin.stream().allMatch(s -> Boolean.TRUE.equals(s.get("youCanSet"))));
        // An admin's client round is conditional on a live client link — said, not hidden.
        assertTrue(asAdmin.stream().filter(s -> TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains((String) s.get("status")))
                .allMatch(s -> s.get("onlyWhen") != null), asAdmin.toString());
    }

    @Test
    void getMyPerformanceIsMineByDefaultAndSomeoneElsesOnlyForAnAdmin() throws Exception {
        Map<String, Object> own = ok(memberToken, "get_my_performance", Map.of("workspaceId", wsA.getId()));
        assertEquals(member.getId(), own.get("userId"));
        assertNotNull(own.get("performance"));
        // Round A2 (owner Q3): penalty points / error logs are gone — no `errors`, and the performance carries only taskCount.
        // Round B (kb-analytics): plus the payroll period it counted (this workspace has none ⇒ the whole workspace, null).
        assertFalse(own.containsKey("errors"), own.toString());
        Map<String, Object> performance = castMap(own.get("performance"));
        assertTrue(java.util.Set.of("taskCount", "periodId", "periodName", "periodStatus", "periodDefaulted")
                .containsAll(performance.keySet()), own.toString());
        assertTrue(performance.containsKey("taskCount"), own.toString());
        assertNull(performance.get("periodId"), own.toString());
        assertEquals(Boolean.TRUE, performance.get("periodDefaulted"), own.toString());

        toolError(memberToken, "get_my_performance", Map.of("workspaceId", wsA.getId(), "userId", admin.getId()));
        assertEquals(member.getId(), ok(adminToken, "get_my_performance", Map.of("workspaceId", wsA.getId(), "userId", member.getId())).get("userId"));
    }

    @Test
    void getLeaderboardWorksForAMember() throws Exception {
        assertNotNull(ok(memberToken, "get_leaderboard", Map.of("workspaceId", wsA.getId())).get("items"));
    }

    @Test
    void getProductionAnalyticsCountsTheGrantedScopeAndDefaultsToOwnForEditors() throws Exception {
        Map<String, Object> asAdmin = ok(adminToken, "get_production_analytics", Map.of("workspaceId", wsA.getId()));
        assertEquals(4, ((Number) asAdmin.get("tasks")).intValue());
        assertNotNull(ok(adminToken, "get_production_analytics", Map.of("workspaceId", wsA.getId(), "from", "2026-01-01", "to", "2026-12-31")));

        Map<String, Object> own = ok(memberToken, "get_production_analytics", Map.of("workspaceId", wsA.getId()));
        assertEquals(1, ((Number) own.get("tasks")).intValue());
        toolError(adminToken, "get_production_analytics", Map.of("workspaceId", wsA.getId(), "from", "2026-13-45"));
    }

    // ---- rào profile qua MỌI tool nhận id (D-BG7-6, BG7-F1) ----------------------------------------------------

    @Test
    void everyToolTakingAWorkspaceIdRefusesAWorkspaceOfAnotherProfile() throws Exception {
        int denied = ErrorCode.WORKSPACE_ACCESS_DENIED.getCode();
        for (String tool : List.of("list_tasks", "list_members", "list_marketplace_tasks", "list_task_statuses",
                "get_my_performance", "get_leaderboard", "get_production_analytics")) {
            // Cùng user là thành viên wsB (profile B): token của A vẫn bị chặn, token của B thì qua ⇒ chặn là do rào profile.
            assertEquals(denied, toolError(memberToken, tool, Map.of("workspaceId", wsB.getId())).get("code"), tool);
            assertEquals(denied, toolError(memberToken, tool, Map.of("workspaceId", "no-such-workspace")).get("code"), tool);
        }
        assertEquals(denied, toolError(memberToken, "search_tasks", Map.of("workspaceId", wsB.getId(), "query", "Other")).get("code"));
        assertEquals(List.of(taskB.getId()), ids(items(ok(memberTokenB, "list_tasks", Map.of("workspaceId", wsB.getId())))));
        assertEquals(List.of(taskB.getId()), ids(items(ok(memberTokenB, "search_tasks", Map.of("workspaceId", wsB.getId(), "query", "Other")))));
    }

    @Test
    void everyToolTakingATaskIdRefusesATaskOfAnotherProfileLikeAMissingTask() throws Exception {
        int notFound = ErrorCode.TASK_NOT_FOUND.getCode();
        for (String tool : List.of("get_task", "get_task_activity")) {
            assertEquals(notFound, toolError(memberToken, tool, Map.of("taskId", taskB.getId())).get("code"), tool);
            assertEquals(notFound, toolError(memberToken, tool, Map.of("taskId", "no-such-task")).get("code"), tool);
        }
        // Cùng user, token của B ⇒ qua: chặn ở trên là do rào profile, không phải thiếu quyền.
        assertEquals(taskB.getId(), ok(memberTokenB, "get_task", Map.of("taskId", taskB.getId())).get("id"));
        assertNotNull(ok(memberTokenB, "get_task_activity", Map.of("taskId", taskB.getId())).get("items"));
    }

    // ---- validation (D-BG7-8) ----------------------------------------------------------------------------------

    @Test
    void invalidArgumentsAreToolErrors() throws Exception {
        toolError(memberToken, "list_tasks", Map.of());
        toolError(memberToken, "list_tasks", Map.of("workspaceId", wsA.getId(), "status", "NOT-A-STATUS"));
        toolError(memberToken, "search_tasks", Map.of("workspaceId", wsA.getId(), "query", ""));
        toolError(memberToken, "get_task", Map.of("taskId", mine.getId(), "unexpected", 1));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private Workspace workspace(Profile profile, String name, boolean marketplaceOpen) {
        return workspaceRepository.save(Workspace.builder().name(name).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE)
                .marketplaceOpen(marketplaceOpen).cycleMonth(9).cycleYear(2026).build());
    }

    private User user(String username, String displayName) {
        return userRepository.save(User.builder().username(username).email(username + "@example.com").displayName(displayName)
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private void grant(User user, Profile profile, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(role).build());
    }

    private void join(User user, Workspace ws, WorkspaceRole role) {
        xyz.hustlytasker.support.TestAccess.withPermissions(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build()), "VIEW_ANALYTICS", "VIEW_MONEY");
    }

    private Task task(Workspace ws, String assigneeId, String status, String title) {
        return taskRepository.save(Task.builder().title(title).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).value(BigDecimal.ZERO)
                .jobPriceUSD(new BigDecimal("120")).profitVND(new BigDecimal("900000")).wageVND(new BigDecimal("500000"))
                .isArchived(false).version(0).build());
    }

    private String token(User user, Profile profile, McpTokenScope scope) {
        String token = McpTokens.generate();
        tokenRepository.save(McpAccessToken.builder().userId(user.getId()).profileId(profile.getId()).name("d")
                .tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(scope)
                .sessionVersion(user.getSessionVersion()).createdAt(LocalDateTime.now().minusMinutes(1))
                .expiresAt(LocalDateTime.now().plusDays(90)).build());
        return token;
    }

    private String rpc(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/mcp").header("Authorization", "Bearer " + token).content(body)
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", "application/json, text/event-stream"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private String call(String token, String tool, Map<String, Object> arguments) throws Exception {
        Map<String, Object> request = Map.of("jsonrpc", "2.0", "id", 7, "method", "tools/call",
                "params", Map.of("name", tool, "arguments", arguments));
        return rpc(token, jsonMapper.writeValueAsString(request));
    }

    private Map<String, Object> ok(String token, String tool, Map<String, Object> arguments) throws Exception {
        String body = call(token, tool, arguments);
        assertEquals(Boolean.FALSE, isError(body), tool + " ⇒ " + body);
        return structured(body);
    }

    /** Lỗi phải là TOOL error ({@code result.isError=true}), không phải lỗi JSON-RPC — để AI đọc được mà tự sửa. */
    private Map<String, Object> toolError(String token, String tool, Map<String, Object> arguments) throws Exception {
        String body = call(token, tool, arguments);
        assertEquals(Boolean.TRUE, isError(body), tool + " " + arguments + " ⇒ " + body);
        Map<String, Object> structured = structured(body);
        return structured == null ? Map.of() : structured;
    }

    private static Boolean isError(String body) {
        List<Boolean> flags = JsonPath.read(body, "$..result.isError");
        return flags.isEmpty() ? null : flags.get(0);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> structured(String body) {
        Map<String, Object> root = jsonMapper.readValue(body, Map.class);
        Map<String, Object> result = (Map<String, Object>) root.get("result");
        return result == null ? null : (Map<String, Object>) result.get("structuredContent");
    }

    private static List<Map<String, Object>> items(Map<String, Object> result) {
        return castList(result.get("items"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    private static List<Object> ids(List<Map<String, Object>> items) {
        return items.stream().map(i -> i.get("id")).toList();
    }
}
