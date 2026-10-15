package xyz.hustlytasker.analytics;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Payroll period round B (KE-HOACH-KY-LUONG §4.6, kb-analytics 2026-10-13) — every report takes an optional {@code periodId}
 * with ONE default rule ({@code PayrollPeriodQuery.reportScope}): the newest OPEN period; none open ⇒ the newest LOCKED/CLOSED
 * one; no period at all ⇒ the whole workspace; {@code periodId=all} ⇒ the whole workspace; another workspace's period or an
 * unknown id ⇒ 404 / 1603, after the access check (a stranger keeps getting 1103). Covered here, against real Postgres and Redis:
 * {@code GET …/analytics}, {@code GET …/analytics/users/{u}/performance}, {@code GET …/leaderboard} (+ its per-period cache and
 * refresh), {@code GET …/production-analytics}, and MCP's {@code get_leaderboard} / {@code get_my_performance} /
 * {@code get_production_analytics}. The task export by period is in {@code MonthlyTaskExportIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReportPeriodIntegrationTest {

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
    @Autowired JwtUtil jwtUtil;
    @Autowired JsonMapper jsonMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired StringRedisTemplate redisTemplate;
    @Autowired McpAccessTokenRepository tokenRepository;

    // ────────────────────────────────────────────── the default rule

    /**
     * The default is the newest OPEN period even when a LOCKED one is newer; with no OPEN period left it is the newest
     * LOCKED/CLOSED one; an explicit id and {@code all} override it. Same answer on all four REST reports.
     */
    @Test
    void theDefaultIsTheNewestOpen_thenTheNewestLockedOrClosed_andPeriodIdOrAllOverrideIt() throws Exception {
        Shop s = shop("rb_default");
        PayrollPeriod closedOld = period(s, "July 2026", PayrollPeriodStatus.CLOSED, 60);
        PayrollPeriod openOld = period(s, "August 2026", PayrollPeriodStatus.OPEN, 30);
        PayrollPeriod lockedNew = period(s, "September 2026", PayrollPeriodStatus.LOCKED, 5);
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "100", openOld);
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "70", lockedNew);
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "1000", closedOld);
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "5", null);
        task(s, s.ed2(), TaskStatusCatalog.COMPLETED, "300", lockedNew);
        task(s, s.ed2(), TaskStatusCatalog.IN_PROGRESS, "40", openOld);

        // 1. No periodId ⇒ August (newest OPEN), although September (LOCKED) is newer.
        analytics(s, null)
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(s.ed1().getId()))
                .andExpect(jsonPath("$.data[0].completedTasks").value(1));
        performance(s, s.ed1(), null)
                .andExpect(jsonPath("$.data.taskCount").value(1))
                .andExpect(jsonPath("$.data.periodId").value(openOld.getId()))
                .andExpect(jsonPath("$.data.periodName").value("August 2026"))
                .andExpect(jsonPath("$.data.periodStatus").value("OPEN"))
                .andExpect(jsonPath("$.data.periodDefaulted").value(true));
        leaderboard(s, null)
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].userId").value(s.ed1().getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(100))
                .andExpect(jsonPath("$.data[1].userId").value(s.ed2().getId()))
                .andExpect(jsonPath("$.data[1].revenue").value(0))
                .andExpect(jsonPath("$.data[1].pendingRevenue").value(40));
        production(s, null)
                .andExpect(jsonPath("$.data.tasks").value(2))
                .andExpect(jsonPath("$.data.completed").value(1))
                .andExpect(jsonPath("$.data.periodId").value(openOld.getId()))
                .andExpect(jsonPath("$.data.periodStatus").value("OPEN"))
                .andExpect(jsonPath("$.data.periodDefaulted").value(true));

        // 2. Explicit periods: July (CLOSED) and September (LOCKED) — each its own numbers.
        performance(s, s.ed1(), closedOld.getId())
                .andExpect(jsonPath("$.data.taskCount").value(1))
                .andExpect(jsonPath("$.data.periodStatus").value("CLOSED"))
                .andExpect(jsonPath("$.data.periodDefaulted").value(false));
        leaderboard(s, closedOld.getId())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].revenue").value(1000));
        leaderboard(s, lockedNew.getId())
                .andExpect(jsonPath("$.data[0].userId").value(s.ed2().getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(300))
                .andExpect(jsonPath("$.data[1].userId").value(s.ed1().getId()))
                .andExpect(jsonPath("$.data[1].revenue").value(70));

        // 3. periodId=all (any case) ⇒ the whole workspace, tasks without a period included.
        performance(s, s.ed1(), "ALL")
                .andExpect(jsonPath("$.data.taskCount").value(4))
                .andExpect(jsonPath("$.data.periodId").value(nullValue()))
                .andExpect(jsonPath("$.data.periodDefaulted").value(false));
        leaderboard(s, "all")
                .andExpect(jsonPath("$.data[0].userId").value(s.ed1().getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(1175))
                .andExpect(jsonPath("$.data[1].revenue").value(300));
        production(s, "all").andExpect(jsonPath("$.data.tasks").value(6));

        // 4. August closed ⇒ no OPEN period left ⇒ September, the newest LOCKED/CLOSED one (not July, not August).
        closeOrLock(openOld, PayrollPeriodStatus.CLOSED);
        analytics(s, null)
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[*].completedTasks").value(org.hamcrest.Matchers.contains(1, 1)));
        performance(s, s.ed2(), null)
                .andExpect(jsonPath("$.data.taskCount").value(1))
                .andExpect(jsonPath("$.data.periodId").value(lockedNew.getId()))
                .andExpect(jsonPath("$.data.periodStatus").value("LOCKED"))
                .andExpect(jsonPath("$.data.periodDefaulted").value(true));
        leaderboard(s, null).andExpect(jsonPath("$.data[0].revenue").value(300));
        production(s, null)
                .andExpect(jsonPath("$.data.tasks").value(2))
                .andExpect(jsonPath("$.data.periodId").value(lockedNew.getId()));
    }

    /** A workspace with no period at all reports the whole workspace — what every report showed before periods existed. */
    @Test
    void aWorkspaceWithoutAnyPeriodReportsTheWholeWorkspace() throws Exception {
        Shop s = shop("rb_none");
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "10", null);
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "20", null);
        task(s, s.ed2(), TaskStatusCatalog.REVISION, "5", null);

        analytics(s, null).andExpect(jsonPath("$.data[0].completedTasks").value(2));
        performance(s, s.ed1(), null)
                .andExpect(jsonPath("$.data.taskCount").value(2))
                .andExpect(jsonPath("$.data.periodId").value(nullValue()))
                .andExpect(jsonPath("$.data.periodName").value(nullValue()))
                .andExpect(jsonPath("$.data.periodStatus").value(nullValue()))
                .andExpect(jsonPath("$.data.periodDefaulted").value(true));
        leaderboard(s, null)
                .andExpect(jsonPath("$.data[0].revenue").value(30))
                .andExpect(jsonPath("$.data[1].pendingRevenue").value(5));
        production(s, null)
                .andExpect(jsonPath("$.data.tasks").value(3))
                .andExpect(jsonPath("$.data.periodId").value(nullValue()))
                .andExpect(jsonPath("$.data.periodDefaulted").value(true));
        // The whole-workspace board keeps the pre-period cache key.
        assertNotNull(redisTemplate.opsForValue().get("leaderboard:v2:" + s.ws().getId()));
    }

    // ────────────────────────────────────────────── two periods, separate numbers, cache per period

    @Test
    void twoPeriodsGiveSeparateNumbers_andTheLeaderboardCacheIsKeyedByThePeriod() throws Exception {
        Shop s = shop("rb_cache");
        PayrollPeriod a = period(s, "A", PayrollPeriodStatus.OPEN, 20);
        PayrollPeriod b = period(s, "B", PayrollPeriodStatus.OPEN, 10);
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "100", a);
        task(s, s.ed2(), TaskStatusCatalog.COMPLETED, "200", b);
        String ws = s.ws().getId();

        leaderboard(s, a.getId())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(s.ed1().getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(100));
        assertNotNull(redisTemplate.opsForValue().get("leaderboard:v2:" + ws + ":" + a.getId()));
        assertNull(redisTemplate.opsForValue().get("leaderboard:v2:" + ws + ":" + b.getId()));
        // B right after A: B's own numbers, never A's cached board.
        leaderboard(s, b.getId())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(s.ed2().getId()))
                .andExpect(jsonPath("$.data[0].revenue").value(200));
        // The default (newest OPEN = B) resolves BEFORE the cache: same key as an explicit B.
        leaderboard(s, null).andExpect(jsonPath("$.data[0].userId").value(s.ed2().getId()));
        analytics(s, a.getId()).andExpect(jsonPath("$.data[0].id").value(s.ed1().getId()));
        analytics(s, b.getId()).andExpect(jsonPath("$.data[0].id").value(s.ed2().getId()));

        // A cached board answers for 24h (C4) — a new task in B shows only after "refresh", and A's board never moves.
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "50", b);
        leaderboard(s, b.getId()).andExpect(jsonPath("$.data.length()").value(1));
        // A poisoned whole-workspace entry never leaks into a period's answer.
        redisTemplate.opsForValue().set("leaderboard:v2:" + ws, "[{\"userId\":\"poison\",\"revenue\":1,\"taskCount\":1}]");
        leaderboard(s, a.getId()).andExpect(jsonPath("$.data[0].userId").value(s.ed1().getId()));

        mockMvc.perform(post("/api/v1/workspaces/" + ws + "/leaderboard/refresh").with(csrf())
                        .header("Authorization", bearer(s.admin())))
                .andExpect(status().isOk());
        // "Refresh" drops the board of EVERY period of the workspace and the whole-workspace one.
        assertNull(redisTemplate.opsForValue().get("leaderboard:v2:" + ws));
        assertNull(redisTemplate.opsForValue().get("leaderboard:v2:" + ws + ":" + a.getId()));
        assertNull(redisTemplate.opsForValue().get("leaderboard:v2:" + ws + ":" + b.getId()));
        leaderboard(s, b.getId())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].revenue").value(200))
                .andExpect(jsonPath("$.data[1].revenue").value(50));
        leaderboard(s, a.getId()).andExpect(jsonPath("$.data[0].revenue").value(100));
    }

    // ────────────────────────────────────────────── foreign periods

    /**
     * Another workspace's period and an unknown id answer the SAME 404 / 1603 on every report — no figure, no cache entry. A
     * stranger asking about a workspace gets the access error (1103) first, whatever period they name.
     */
    @Test
    void aForeignOrUnknownPeriodIs1603OnEveryReport_andAStrangerStillGets1103() throws Exception {
        Shop mine = shop("rb_mine");
        Shop other = shop("rb_other");
        PayrollPeriod foreign = period(other, "October 2026", PayrollPeriodStatus.OPEN, 1);
        task(other, other.ed1(), TaskStatusCatalog.COMPLETED, "999", foreign);
        PayrollPeriod own = period(mine, "October 2026", PayrollPeriodStatus.OPEN, 1);

        for (String periodId : List.of(foreign.getId(), UUID.randomUUID().toString())) {
            for (ResultActions call : List.of(analytics(mine, periodId), performance(mine, mine.ed1(), periodId),
                    leaderboard(mine, periodId), production(mine, periodId))) {
                call.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1603));
            }
        }
        assertNull(redisTemplate.opsForValue().get("leaderboard:v2:" + mine.ws().getId() + ":" + foreign.getId()));

        // The admin of `other` asking about `mine` (not a member): 1103 / 403, never 1603 — even with mine's real period.
        mockMvc.perform(get("/api/v1/workspaces/" + mine.ws().getId() + "/analytics")
                        .param("periodId", own.getId()).header("Authorization", bearer(other.admin())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        mockMvc.perform(get("/api/v1/workspaces/" + mine.ws().getId() + "/leaderboard")
                        .param("periodId", foreign.getId()).header("Authorization", bearer(other.admin())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        // An editor of `mine` reading their own performance with mine's period: fine (self branch).
        mockMvc.perform(get("/api/v1/workspaces/" + mine.ws().getId() + "/analytics/users/" + mine.ed1().getId()
                        + "/performance").param("periodId", own.getId()).header("Authorization", bearer(mine.ed1())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodId").value(own.getId()));
    }

    // ────────────────────────────────────────────── MCP report tools

    @Test
    void mcpReportToolsTakeAnOptionalPeriodId_withTheSameDefault_andNameThePeriod() throws Exception {
        Shop s = shop("rb_mcp");
        grant(s.admin(), s.profile(), ProfileRole.ADMIN);
        String token = token(s.admin(), s.profile());
        PayrollPeriod locked = period(s, "September 2026", PayrollPeriodStatus.LOCKED, 30);
        PayrollPeriod open = period(s, "October 2026", PayrollPeriodStatus.OPEN, 3);
        task(s, s.ed1(), TaskStatusCatalog.COMPLETED, "100", open);
        task(s, s.ed2(), TaskStatusCatalog.COMPLETED, "400", locked);
        task(s, s.ed2(), TaskStatusCatalog.COMPLETED, "1", null);
        String ws = s.ws().getId();

        // Without periodId: the newest OPEN period, named in the result.
        Map<String, Object> board = ok(token, "get_leaderboard", Map.of("workspaceId", ws));
        assertEquals(open.getId(), board.get("periodId"));
        assertEquals("October 2026", board.get("periodName"));
        assertEquals("OPEN", board.get("periodStatus"));
        assertEquals(Boolean.TRUE, board.get("periodDefaulted"));
        assertEquals(List.of(s.ed1().getId()), items(board).stream().map(i -> i.get("userId")).toList());
        // With periodId: that period.
        Map<String, Object> lockedBoard = ok(token, "get_leaderboard", Map.of("workspaceId", ws, "periodId", locked.getId()));
        assertEquals("LOCKED", lockedBoard.get("periodStatus"));
        assertEquals(Boolean.FALSE, lockedBoard.get("periodDefaulted"));
        assertEquals(List.of(s.ed2().getId()), items(lockedBoard).stream().map(i -> i.get("userId")).toList());

        Map<String, Object> perf = castMap(ok(token, "get_my_performance",
                Map.of("workspaceId", ws, "userId", s.ed2().getId())).get("performance"));
        assertEquals(0, ((Number) perf.get("taskCount")).intValue(), "ed2 has nothing in October");
        assertEquals(open.getId(), perf.get("periodId"));
        assertEquals(Boolean.TRUE, perf.get("periodDefaulted"));
        Map<String, Object> perfAll = castMap(ok(token, "get_my_performance",
                Map.of("workspaceId", ws, "userId", s.ed2().getId(), "periodId", "all")).get("performance"));
        assertEquals(2, ((Number) perfAll.get("taskCount")).intValue());
        assertNull(perfAll.get("periodId"));
        assertFalse(perfAll.containsKey("totalPenalty"));

        Map<String, Object> production = ok(token, "get_production_analytics", Map.of("workspaceId", ws));
        assertEquals(1, ((Number) production.get("tasks")).intValue());
        assertEquals(open.getId(), production.get("periodId"));
        Map<String, Object> productionLocked = ok(token, "get_production_analytics",
                Map.of("workspaceId", ws, "periodId", locked.getId()));
        assertEquals(1, ((Number) productionLocked.get("tasks")).intValue());
        assertEquals("September 2026", productionLocked.get("periodName"));
        assertEquals(3, ((Number) ok(token, "get_production_analytics", Map.of("workspaceId", ws, "periodId", "all"))
                .get("tasks")).intValue());

        // Another workspace's period: a tool error 1603 on all three.
        Shop other = shop("rb_mcp_other");
        PayrollPeriod foreign = period(other, "October 2026", PayrollPeriodStatus.OPEN, 1);
        for (String tool : List.of("get_leaderboard", "get_my_performance", "get_production_analytics")) {
            assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND.getCode(),
                    ((Number) toolError(token, tool, Map.of("workspaceId", ws, "periodId", foreign.getId())).get("code")).intValue(),
                    tool);
        }

        // The three tools advertise periodId in their input schema.
        String list = rpc(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        for (String tool : List.of("get_leaderboard", "get_my_performance", "get_production_analytics")) {
            List<Object> props = JsonPath.read(list, "$.result.tools[?(@.name == '" + tool + "')].inputSchema.properties.periodId");
            assertEquals(1, props.size(), tool);
        }
    }

    // ────────────────────────────────────────────── helpers

    private record Shop(Profile profile, Workspace ws, User admin, User ed1, User ed2) {
    }

    private Shop shop(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = user(tag + "_admin", "Admin " + tag);
        User ed1 = user(tag + "_ed1", "Ed One " + tag);
        User ed2 = user(tag + "_ed2", "Ed Two " + tag);
        join(admin, ws, WorkspaceRole.ADMIN);
        join(ed1, ws, WorkspaceRole.MEMBER);
        join(ed2, ws, WorkspaceRole.MEMBER);
        return new Shop(profile, ws, admin, ed1, ed2);
    }

    private User user(String tag, String displayName) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).displayName(displayName).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private void join(User user, Workspace ws, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        if (role == WorkspaceRole.ADMIN) {
            xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), user.getId(), "VIEW_WORKLOAD");
            xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), user.getId(), "VIEW_ANALYTICS");
            xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), user.getId(), "VIEW_MONEY");
        }
    }

    private void grant(User user, Profile profile, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(role).build());
    }

    /** A payroll period created {@code daysAgo} days ago ("newest" = greatest createdAt), with the stamps its status needs. */
    private PayrollPeriod period(Shop s, String name, PayrollPeriodStatus status, int daysAgo) {
        LocalDateTime now = LocalDateTime.now();
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(s.ws().getId())
                .profileId(s.profile().getId()).name(name).status(status)
                .lockedAt(status == PayrollPeriodStatus.OPEN ? null : now)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null).build());
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET \"createdAt\" = ? WHERE id = ?", now.minusDays(daysAgo), period.getId());
        return period;
    }

    private void closeOrLock(PayrollPeriod period, PayrollPeriodStatus status) {
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET status = ?, \"lockedAt\" = now(), "
                + "\"closedAt\" = CASE WHEN ? = 'CLOSED' THEN now() ELSE NULL END WHERE id = ?",
                status.name(), status.name(), period.getId());
    }

    /** A task labelled with {@code period} (null = without one) — the INSERT writes payrollPeriodId (updatable=false only). */
    private Task task(Shop s, User assignee, String status, String value, PayrollPeriod period) {
        return taskRepository.save(Task.builder().title("rb-" + UUID.randomUUID()).workspaceId(s.ws().getId())
                .profileId(s.profile().getId()).assigneeId(assignee.getId()).status(status).value(new BigDecimal(value))
                .payrollPeriodId(period == null ? null : period.getId())
                .isArchived(false).version(0).build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private ResultActions report(String url, User caller, String periodId) throws Exception {
        var req = get(url).header("Authorization", bearer(caller));
        if (periodId != null) {
            req = req.param("periodId", periodId);
        }
        return mockMvc.perform(req);
    }

    private ResultActions analytics(Shop s, String periodId) throws Exception {
        return report("/api/v1/workspaces/" + s.ws().getId() + "/analytics", s.admin(), periodId);
    }

    private ResultActions performance(Shop s, User target, String periodId) throws Exception {
        return report("/api/v1/workspaces/" + s.ws().getId() + "/analytics/users/" + target.getId() + "/performance",
                s.admin(), periodId);
    }

    private ResultActions leaderboard(Shop s, String periodId) throws Exception {
        return report("/api/v1/workspaces/" + s.ws().getId() + "/leaderboard", s.admin(), periodId);
    }

    private ResultActions production(Shop s, String periodId) throws Exception {
        return report("/api/v1/workspaces/" + s.ws().getId() + "/production-analytics", s.admin(), periodId);
    }

    // ---- MCP (same JSON-RPC helpers as McpReadToolsIntegrationTest) ----

    private String token(User user, Profile profile) {
        String token = McpTokens.generate();
        tokenRepository.save(McpAccessToken.builder().userId(user.getId()).profileId(profile.getId()).name("rb")
                .tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(McpTokenScope.READ)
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

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("items");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }
}
