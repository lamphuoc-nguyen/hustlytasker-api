package xyz.hustlytasker.tenant.access;

import org.junit.jupiter.api.BeforeEach;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** R2/R3 adversarial HTTP checks: scope intersection, revocation, money and independent workspace content. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ScopedViewsAndContentIntegrationTest {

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

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private JdbcTemplate jdbc;

    private MemberAccessFixture f;

    @BeforeEach
    void setUp() {
        f = new MemberAccessFixture(mockMvc, jwtUtil, userRepository, profileRepository, profileAccessRepository,
                workspaceRepository, workspaceMemberRepository, jdbc);
    }

    @Autowired private TaskRepository taskRepository;
    @Autowired private xyz.hustlytasker.mcp.tool.GetProductionAnalyticsTool productionTool;
    @Autowired private xyz.hustlytasker.mcp.tool.GetLeaderboardTool leaderboardTool;
    @Autowired private xyz.hustlytasker.mcp.tool.GetMyPerformanceTool performanceTool;
    @Autowired private xyz.hustlytasker.mcp.tool.GetTaskTool taskTool;

    private xyz.hustlytasker.mcp.server.McpCallContext mcp(MemberAccessFixture.Team team, User user, java.util.Map<String, Object> args) {
        return new xyz.hustlytasker.mcp.server.McpCallContext(new xyz.hustlytasker.mcp.server.McpCaller(
                "test-token", user.getId(), user.getUsername(), team.profile().getId(),
                xyz.hustlytasker.mcp.entity.McpTokenScope.READ, LocalDateTime.now().plusHours(1)), args);
    }

    @Test
    void mcpUsesTheSameScopeAndMoneyRulesAndRechecksRevocation() throws Exception {
        var team = f.team(); var editor = f.member(team, WorkspaceRole.MEMBER); var colleague = f.member(team, WorkspaceRole.MEMBER);
        int a = f.client(team.profile(), "A", null), b = f.client(team.profile(), "B", null);
        Task mine = task(team, editor, a, null); task(team, colleague, a, null); task(team, colleague, b, null);
        var args = java.util.Map.<String, Object>of("workspaceId", team.ws(), "periodId", "all");
        var own = (xyz.hustlytasker.task.dto.response.ProductionAnalyticsResponse) productionTool.call(mcp(team, editor, args));
        assertEquals(1, own.tasks());
        f.grant(team, team.owner(), editor, "VIEW_ANALYTICS", MemberAccessFixture.projects(a)).andExpect(status().isOk());
        var project = (xyz.hustlytasker.task.dto.response.ProductionAnalyticsResponse) productionTool.call(mcp(team, editor, args));
        assertEquals(2, project.tasks());
        var data = (java.util.Map<?, ?>) leaderboardTool.call(mcp(team, editor, args));
        var board = (java.util.List<?>) data.get("items");
        assertEquals(2, board.size());
        for (Object item : board) {
            var row = (xyz.hustlytasker.analytics.dto.response.LeaderboardEntryResponse) item;
            if (row.getUserId().equals(editor.getId())) assertEquals(0, new BigDecimal("100").compareTo(row.getRevenue()));
            else { assertNull(row.getRevenue()); assertNull(row.getPendingRevenue()); assertNull(row.getTentativeRevenue()); }
        }
        var taskResponse = (xyz.hustlytasker.task.dto.response.TaskResponse) taskTool.call(mcp(team, editor, java.util.Map.of("taskId", mine.getId())));
        assertNull(taskResponse.getJobPriceUSD()); assertNotNull(taskResponse.getWageVND());
        f.grant(team, team.owner(), editor, "VIEW_ANALYTICS", MemberAccessFixture.mode("OFF")).andExpect(status().isOk());
        for (var tool : java.util.List.<xyz.hustlytasker.mcp.server.McpTool>of(productionTool, leaderboardTool, performanceTool)) {
            var error = assertThrows(xyz.hustlytasker.common.exception.AppException.class, () -> tool.call(mcp(team, editor, args)));
            assertEquals(xyz.hustlytasker.common.exception.ErrorCode.VIEW_NOT_PERMITTED, error.getErrorCode());
        }
    }

    @Test
    void warmOwnerLeaderboardCacheNeverLeaksOtherPeoplesPayAndMoneyDoesNotGrantTaskAccess() throws Exception {
        var team = f.team(); var editor = f.member(team, WorkspaceRole.MEMBER); var colleague = f.member(team, WorkspaceRole.MEMBER);
        int client = f.client(team.profile(), "A", null);
        task(team, editor, client, null); Task other = task(team, colleague, client, null);
        read(team, team.owner(), "/leaderboard?periodId=all").andExpect(status().isOk());
        f.grant(team, team.owner(), editor, "VIEW_ANALYTICS", MemberAccessFixture.mode("WORKSPACE")).andExpect(status().isOk());
        read(team, editor, "/leaderboard?periodId=all").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.userId == '" + colleague.getId() + "')].revenue", containsInAnyOrder(nullValue())));
        f.grant(team, team.owner(), editor, "VIEW_MONEY", MemberAccessFixture.mode("WORKSPACE")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/tasks/" + other.getId()).header("Authorization", f.bearer(editor))).andExpect(status().isNotFound());
        f.reset(team, team.owner(), editor, "VIEW_MONEY").andExpect(status().isOk());
        read(team, editor, "/leaderboard?periodId=all").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.userId == '" + colleague.getId() + "')].revenue", containsInAnyOrder(nullValue())));
    }

    private Task task(MemberAccessFixture.Team team, User user, int client, String folder) {
        return taskRepository.save(Task.builder().title("Scope task").workspaceId(team.ws())
                .profileId(team.profile().getId()).assigneeId(user.getId()).clientId(client).projectFolderId(folder)
                .status(TaskStatusCatalog.COMPLETED).deadline(LocalDateTime.now().plusDays(1))
                .value(new BigDecimal("100")).wageVND(new BigDecimal("100"))
                .jobPriceUSD(new BigDecimal("999")).profitVND(new BigDecimal("500")).build());
    }

    private String folder(MemberAccessFixture.Team team, int client) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"ProjectFolder\" (id, \"workspaceId\", \"clientId\", name, \"updatedAt\") VALUES (?, ?, ?, ?, now())",
                id, team.ws(), client, "Folder " + id);
        return id;
    }

    private ResultActions read(MemberAccessFixture.Team team, User caller, String suffix) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + team.ws() + suffix).header("Authorization", f.bearer(caller)));
    }

    private ResultActions brief(MemberAccessFixture.Team team, User caller, int client, String body) throws Exception {
        return mockMvc.perform(put("/api/v1/workspaces/" + team.ws() + "/crm/clients/" + client + "/brief")
                .with(csrf()).header("Authorization", f.bearer(caller)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void ownViewsExcludeOtherPeopleAndCalendarNeverContainsMoney() throws Exception {
        var team = f.team(); var editor = f.member(team, WorkspaceRole.MEMBER); var other = f.member(team, WorkspaceRole.MEMBER);
        int client = f.client(team.profile(), "A", null);
        Task mine = task(team, editor, client, null); task(team, other, client, null);
        read(team, editor, "/calendar/tasks").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(mine.getId()))
                .andExpect(jsonPath("$.data.items[0].value").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].jobPriceUSD").doesNotExist());
        read(team, editor, "/analytics?periodId=all").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].id").value(editor.getId()));
        read(team, editor, "/production-analytics?periodId=all").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks").value(1));
        read(team, editor, "/leaderboard?periodId=all").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void projectAndFolderFiltersIntersectAndCrossWorkspaceLocationsFail() throws Exception {
        var team = f.team(); var foreign = f.team(); var editor = f.member(team, WorkspaceRole.MEMBER);
        int a = f.client(team.profile(), "A", null), b = f.client(team.profile(), "B", null);
        String a1 = folder(team, a), a2 = folder(team, a), outside = folder(foreign, f.client(foreign.profile(), "Other", null));
        Task wanted = task(team, team.owner(), a, a1); task(team, team.owner(), a, a2); task(team, team.owner(), b, null);
        for (String permission : new String[]{"VIEW_CALENDAR", "VIEW_WORKLOAD", "VIEW_ANALYTICS"}) {
            f.grant(team, team.owner(), editor, permission, MemberAccessFixture.projects(a)).andExpect(status().isOk());
        }
        read(team, editor, "/calendar/tasks?projectFolderId=" + a1).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.items[0].id").value(wanted.getId()));
        read(team, editor, "/production-analytics?periodId=all&projectFolderId=" + a2)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.tasks").value(1));
        read(team, editor, "/analytics?periodId=all&clientId=" + b).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1615));
        read(team, editor, "/project-folders?clientId=" + a).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
        read(team, team.owner(), "/calendar/tasks?clientId=" + b + "&projectFolderId=" + a1)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1615));
        read(team, team.owner(), "/calendar/tasks?projectFolderId=" + outside).andExpect(status().isForbidden());
        read(foreign, editor, "/calendar/tasks").andExpect(status().isForbidden());
    }

    @Test
    void revocationAppliesToPersonalPerformanceAndEveryNextRead() throws Exception {
        var team = f.team(); var editor = f.member(team, WorkspaceRole.MEMBER);
        task(team, editor, f.client(team.profile(), "A", null), null);
        String personal = "/analytics/users/" + editor.getId() + "/performance?periodId=all";
        read(team, editor, personal).andExpect(status().isOk()).andExpect(jsonPath("$.data.taskCount").value(1));
        f.grant(team, team.owner(), editor, "VIEW_ANALYTICS", MemberAccessFixture.mode("OFF")).andExpect(status().isOk());
        read(team, editor, personal).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1615));
        read(team, editor, "/leaderboard?periodId=all").andExpect(status().isForbidden());
        read(team, editor, "/production-analytics?periodId=all").andExpect(status().isForbidden());
    }

    @Test
    void supervisorWithoutMoneyCannotReadFinanceOrOthersPrices() throws Exception {
        var team = f.team(); var supervisor = f.member(team, WorkspaceRole.ADMIN); var editor = f.member(team, WorkspaceRole.MEMBER);
        int client = f.client(team.profile(), "A", null); Task task = task(team, editor, client, null);
        jdbc.update("UPDATE \"Client\" SET \"depositBalance\" = 450 WHERE id = ?", client);
        read(team, supervisor, "/crm/clients").andExpect(jsonPath("$.data[0].depositBalance", nullValue()));
        mockMvc.perform(get("/api/v1/tasks/" + task.getId()).header("Authorization", f.bearer(supervisor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.jobPriceUSD", nullValue()))
                .andExpect(jsonPath("$.data.value", nullValue())).andExpect(jsonPath("$.data.profitVND", nullValue()));
        read(team, supervisor, "/tasks/export/monthly.xlsx").andExpect(status().isForbidden());
        f.grant(team, team.owner(), supervisor, "VIEW_MONEY", MemberAccessFixture.projects(client)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/tasks/" + task.getId()).header("Authorization", f.bearer(supervisor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.jobPriceUSD").value(999));
        read(team, supervisor, "/crm/clients").andExpect(jsonPath("$.data[0].depositBalance").value(450));
        f.reset(team, team.owner(), supervisor, "VIEW_MONEY").andExpect(status().isOk());
        read(team, supervisor, "/crm/clients/" + client).andExpect(jsonPath("$.data.depositBalance", nullValue()));
        mockMvc.perform(get("/api/v1/tasks/" + task.getId()).header("Authorization", f.bearer(supervisor)))
                .andExpect(jsonPath("$.data.jobPriceUSD", nullValue()));
    }

    @Test
    void briefRightsArePerPersonAndRevocationPreventsFurtherSaves() throws Exception {
        var team = f.team(); var editor = f.member(team, WorkspaceRole.MEMBER); var other = f.member(team, WorkspaceRole.MEMBER);
        int client = f.client(team.profile(), "A", null);
        String body = "{\"brief\":\"<p>First</p>\",\"baseRevision\":0}";
        brief(team, editor, client, body).andExpect(status().isForbidden());
        f.grant(team, team.owner(), editor, "EDIT_BRIEF", MemberAccessFixture.projects(client)).andExpect(status().isOk());
        brief(team, editor, client, body).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        brief(team, other, client, body).andExpect(status().isForbidden());
        brief(team, editor, client, body).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1616))
                .andExpect(jsonPath("$.data.revision").value(1)).andExpect(jsonPath("$.data.brief").value("<p>First</p>"));
        f.reset(team, team.owner(), editor, "EDIT_BRIEF").andExpect(status().isOk());
        brief(team, editor, client, "{\"brief\":\"Lost\",\"baseRevision\":1}").andExpect(status().isForbidden());
    }

    @Test
    void workspaceBriefsHaveIndependentRevisionsAndNeverFallBackToShared() throws Exception {
        var team = f.team(); int client = f.client(team.profile(), "Shared", null);
        Workspace second = workspaceRepository.save(Workspace.builder().name("Second").profileId(team.profile().getId()).status(WorkspaceStatus.ACTIVE).build());
        f.join(second, team.owner(), WorkspaceRole.OWNER);
        var other = new MemberAccessFixture.Team(team.profile(), second, team.owner());
        jdbc.update("UPDATE \"Client\" SET brief = '<p>Legacy</p>' WHERE id = ?", client);
        read(team, team.owner(), "/crm/clients/" + client + "/brief").andExpect(jsonPath("$.data.brief", nullValue()));
        brief(team, team.owner(), client, "{\"brief\":\"One\",\"baseRevision\":0}").andExpect(status().isOk());
        brief(other, team.owner(), client, "{\"brief\":\"Two\",\"baseRevision\":0}").andExpect(status().isOk());
        read(team, team.owner(), "/crm/clients/" + client + "/brief").andExpect(jsonPath("$.data.brief").value("One"));
        read(other, team.owner(), "/crm/clients/" + client + "/brief").andExpect(jsonPath("$.data.brief").value("Two"));
        assertEquals("<p>Legacy</p>", jdbc.queryForObject("SELECT brief FROM \"Client\" WHERE id = ?", String.class, client));
    }

    private MemberAccessFixture.Team anotherWorkspace(MemberAccessFixture.Team team) {
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Other workspace").profileId(team.profile().getId()).status(WorkspaceStatus.ACTIVE).build());
        f.join(ws, team.owner(), WorkspaceRole.OWNER);
        return new MemberAccessFixture.Team(team.profile(), ws, team.owner());
    }

    private ResultActions write(MemberAccessFixture.Team team, User user, String suffix, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + team.ws() + suffix).with(csrf())
                .header("Authorization", f.bearer(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void linksAreIndependentAndBriefGrantDoesNotGrantLinks() throws Exception {
        var team = f.team(); var second = anotherWorkspace(team); var editor = f.member(team, WorkspaceRole.MEMBER);
        int client = f.client(team.profile(), "Project", null);
        String path = "/crm/clients/" + client + "/links";
        f.grant(team, team.owner(), editor, "EDIT_BRIEF", MemberAccessFixture.projects(client)).andExpect(status().isOk());
        write(team, editor, path, "{\"url\":\"https://example.com\",\"label\":\"One\",\"access\":\"VIEW\"}").andExpect(status().isForbidden());
        f.grant(team, team.owner(), editor, "EDIT_LINKS", MemberAccessFixture.projects(client)).andExpect(status().isOk());
        String response = write(team, editor, path, "{\"url\":\"https://example.com\",\"label\":\"One\",\"access\":\"VIEW\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(response, "$.data.id");
        read(second, team.owner(), path).andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(delete("/api/v1/workspaces/" + second.ws() + path + "/" + id).with(csrf()).header("Authorization", f.bearer(team.owner())))
                .andExpect(status().isNotFound());
        f.reset(team, team.owner(), editor, "EDIT_LINKS").andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/workspaces/" + team.ws() + path + "/" + id).with(csrf()).header("Authorization", f.bearer(editor)))
                .andExpect(status().isForbidden());
        read(team, team.owner(), path).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void contactsAreWorkspaceOwnedAndProjectGrantCannotEditBrandWideContacts() throws Exception {
        var team = f.team(); var second = anotherWorkspace(team); var editor = f.member(team, WorkspaceRole.MEMBER);
        int brand = f.client(team.profile(), "Brand", null), project = f.client(team.profile(), "Project", brand);
        String path = "/crm/clients/" + brand + "/contacts";
        f.grant(team, team.owner(), editor, "EDIT_CONTACTS", MemberAccessFixture.projects(project)).andExpect(status().isOk());
        write(team, editor, path, "{\"name\":\"Brand-wide\"}").andExpect(status().isForbidden());
        String response = write(team, editor, path, "{\"name\":\"Scoped\",\"projectId\":" + project + "}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(response, "$.data.id");
        read(team, editor, path + "?projectId=" + project).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
        read(team, editor, path).andExpect(status().isForbidden());
        read(second, team.owner(), path).andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(put("/api/v1/workspaces/" + second.ws() + path + "/" + id).with(csrf()).header("Authorization", f.bearer(team.owner()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Wrong workspace\"}")).andExpect(status().isNotFound());
        f.reset(team, team.owner(), editor, "EDIT_CONTACTS").andExpect(status().isOk());
        read(team, editor, path + "?projectId=" + project).andExpect(status().isForbidden());
    }

    @Test
    void archivingConvertedContactRevokesOnlyItsWorkspaceLegacyInvites() throws Exception {
        var team = f.team(); var second = anotherWorkspace(team); int brand = f.client(team.profile(), "Brand", null);
        Task one = task(team, team.owner(), brand, null), two = task(second, team.owner(), brand, null);
        String original = UUID.randomUUID().toString(), copy = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"ClientContact\" (id,\"profileId\",\"clientId\",name,\"emailUnsubscribeToken\") VALUES (?,?,?,'Legacy',?)", original, team.profile().getId(), brand, UUID.randomUUID().toString());
        jdbc.update("INSERT INTO \"ClientContact\" (id,\"profileId\",\"clientId\",name,\"emailUnsubscribeToken\",\"workspaceId\",\"legacyContactId\") VALUES (?,?,?,'Copy',?,?,?)", copy, team.profile().getId(), brand, UUID.randomUUID().toString(), team.ws(), original);
        for (Task task : new Task[]{one, two}) {
            jdbc.update("INSERT INTO \"ClientInvite\" (id,\"workspaceId\",\"contactId\",\"taskId\",\"tokenHash\",\"tokenEncrypted\") VALUES (?,?,?,?,?,'fixture')", UUID.randomUUID().toString(), task.getWorkspaceId(), original, task.getId(), UUID.randomUUID().toString());
        }
        mockMvc.perform(delete("/api/v1/workspaces/" + team.ws() + "/crm/clients/" + brand + "/contacts/" + copy)
                .with(csrf()).header("Authorization", f.bearer(team.owner()))).andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM \"ClientInvite\" WHERE \"contactId\"=? AND \"workspaceId\"=? AND \"revokedAt\" IS NOT NULL", Integer.class, original, team.ws()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM \"ClientInvite\" WHERE \"contactId\"=? AND \"workspaceId\"=? AND \"revokedAt\" IS NULL", Integer.class, original, second.ws()));
        assertNull(jdbc.queryForObject("SELECT \"archivedAt\" FROM \"ClientContact\" WHERE id=?", java.sql.Timestamp.class, original));
    }

    @Test
    void simultaneousFirstBriefSavesHaveExactlyOneWinner() throws Exception {
        var team = f.team(); int client = f.client(team.profile(), "Concurrent brief", null);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var start = new java.util.concurrent.CountDownLatch(1);
            var requests = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 4; i++) {
                int writer = i;
                requests.add(pool.submit(() -> {
                    start.await();
                    return brief(team, team.owner(), client, "{\"brief\":\"Writer " + writer + "\",\"baseRevision\":0}")
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            var statuses = new java.util.ArrayList<Integer>();
            for (var request : requests) statuses.add(request.get(30, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, statuses.stream().filter(code -> code == 200).count());
            assertEquals(3, statuses.stream().filter(code -> code == 409).count());
        }
        assertEquals(1L, jdbc.queryForObject("SELECT revision FROM \"ProjectWorkspaceBrief\" WHERE \"workspaceId\"=? AND \"clientId\"=?", Long.class, team.ws(), client));
    }

    @Test
    void moneyRevocationClosesSalaryAndRankingButKeepsOwnPay() throws Exception {
        var team = f.team(); var supervisor = f.member(team, WorkspaceRole.ADMIN);
        f.profileRole(team.profile(), supervisor, ProfileRole.ADMIN);
        String json = write(team, team.owner(), "/payroll/periods", "{\"name\":\"Permission test\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String period = com.jayway.jsonpath.JsonPath.read(json, "$.data.id");
        read(team, supervisor, "/payroll/periods/" + period).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1615));
        f.grant(team, team.owner(), supervisor, "VIEW_MONEY", MemberAccessFixture.mode("WORKSPACE")).andExpect(status().isOk());
        read(team, supervisor, "/payroll/periods/" + period).andExpect(status().isOk());
        f.reset(team, team.owner(), supervisor, "VIEW_MONEY").andExpect(status().isOk());
        read(team, supervisor, "/payroll/periods/" + period + "/ranking").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1615));
        read(team, supervisor, "/payroll/me/pending?periodId=" + period).andExpect(status().isOk());
    }
}
