package xyz.hustlytasker.mcp;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.jayway.jsonpath.JsonPath;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpCaller;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpToolInvoker;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BG7 E — tool ghi của {@code /api/mcp}: phạm vi token (D-BG7-10), trần ghi theo user (D-BG7-12), chú thích tool (D-BG7-11 (1)),
 * luật vai trò/CAS/GRACE vẫn nằm ở service, {@code create_task} chống trùng (D-BG7-14), bulk trần 50, {@code add_comment} luôn
 * INTERNAL, claim luôn cho chính mình, dấu {@code via=mcp} trên dòng AUTH_AUDIT và AuditLog (D-BG7-13). Hạng D và khoá kỳ lương
 * không lặp lại ở đây: tool đi đúng đường service mà test của chúng (P-rank, AF F4) đã ghim.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class McpWriteToolsIntegrationTest {

    static final int WRITES_PER_MINUTE = 10;
    /** Số của {@code ErrorCode.MCP_WRITE_SCOPE_REQUIRED} / {@code MCP_BULK_LIMIT_EXCEEDED} — viết số để lượt đỏ biên dịch được trên main cũ. */
    static final int MCP_WRITE_SCOPE_REQUIRED = 1419;
    static final int MCP_BULK_LIMIT_EXCEEDED = 1420;
    // No restore_task (W4 review, R1): restoring reopens a closed task — the admin's own action in the app, never an AI's.
    static final Set<String> WRITE_TOOLS = Set.of("create_task", "update_task", "update_task_status", "assign_task", "unassign_task",
            "bulk_update_status", "bulk_assign", "bulk_update", "claim_task", "return_task", "set_marketplace_open",
            "add_comment");
    static final Set<String> DESTRUCTIVE = Set.of("update_task_status", "assign_task", "unassign_task", "bulk_update_status",
            "bulk_assign", "bulk_update", "set_marketplace_open");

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
        registry.add("app.mcp.writes-per-minute", () -> WRITES_PER_MINUTE);
    }

    @MockitoBean JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired xyz.hustlytasker.task.repository.TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Autowired xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired TaskCommentRepository taskCommentRepository;
    @Autowired xyz.hustlytasker.review.repository.ReviewFolderRepository reviewFolderRepository;
    @Autowired xyz.hustlytasker.review.repository.ReviewAssetRepository reviewAssetRepository;
    @Autowired xyz.hustlytasker.review.repository.ReviewVersionRepository reviewVersionRepository;
    @Autowired xyz.hustlytasker.review.repository.ShareLinkRepository shareLinkRepository;
    @Autowired McpAccessTokenRepository tokenRepository;
    @Autowired McpToolInvoker invoker;
    @Autowired xyz.hustlytasker.notification.repository.NotificationRepository notificationRepository;
    @Autowired AuditLogService auditLogService;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;
    @Autowired xyz.hustlytasker.payroll.repository.PayrollPeriodRepository payrollPeriodRepository;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    Profile profile;
    Workspace ws;
    User admin;
    User member;
    Token adminToken;
    Token memberToken;
    Token memberReadToken;
    Task mine;
    Task open;
    Task adminTask;
    Task cancelled;
    String tag;

    @BeforeEach
    void seed() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        profile = profileRepository.save(Profile.builder().name("e_p_" + tag).build());
        ws = workspaceRepository.save(Workspace.builder().name("e_ws_" + tag).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).cycleMonth(9).cycleYear(2026).build());
        admin = user("e_adm_" + tag);
        member = user("e_mem_" + tag);
        grant(admin, profile, ProfileRole.ADMIN);
        grant(member, profile, ProfileRole.USER);
        join(admin, ws, WorkspaceRole.ADMIN);
        join(member, ws, WorkspaceRole.MEMBER);
        adminToken = token(admin, profile, McpTokenScope.READ_WRITE);
        memberToken = token(member, profile, McpTokenScope.READ_WRITE);
        memberReadToken = token(member, profile, McpTokenScope.READ);

        mine = task(ws, member.getId(), TaskStatusCatalog.ASSIGNED, "Mine " + tag, false);
        open = task(ws, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, "Open " + tag, false);
        adminTask = task(ws, admin.getId(), TaskStatusCatalog.IN_PROGRESS, "Admin " + tag, false);
        cancelled = task(ws, null, TaskStatusCatalog.CANCELLED, "Cancelled " + tag, true);
    }

    @AfterEach
    void restore() {
        billingProperties.setEnforcementStart("");
        SecurityContextHolder.clearContext();
        MDC.clear();
    }

    // ---- phạm vi token + chú thích (D-BG7-10, D-BG7-11 (1)) -------------------------------------------------

    @Test
    void writeToolsAreListedWithTheirHintsForAReadWriteTokenAndHiddenFromAReadToken() throws Exception {
        String rw = rpc(adminToken.value, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        List<String> names = JsonPath.read(rw, "$.result.tools[*].name");
        assertTrue(names.containsAll(WRITE_TOOLS), names.toString());
        for (String tool : WRITE_TOOLS) {
            assertEquals(List.of(false), JsonPath.read(rw, "$.result.tools[?(@.name == '" + tool + "')].annotations.readOnlyHint"), tool);
            assertEquals(List.of(DESTRUCTIVE.contains(tool)),
                    JsonPath.read(rw, "$.result.tools[?(@.name == '" + tool + "')].annotations.destructiveHint"), tool);
        }

        String ro = rpc(memberReadToken.value, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        List<String> readOnly = JsonPath.read(ro, "$.result.tools[*].name");
        assertTrue(readOnly.contains("get_task"), readOnly.toString());
        assertTrue(readOnly.stream().noneMatch(WRITE_TOOLS::contains), readOnly.toString());
    }

    @Test
    void aReadTokenCannotRunAWriteToolByName() throws Exception {
        String body = call(memberReadToken.value, "add_comment", Map.of("taskId", mine.getId(), "body", "hi"));
        assertNotEquals(Boolean.FALSE, isError(body), body);
        assertTrue(taskCommentRepository.findByTaskIdAndDeletedFalseOrderByCreatedAtAsc(mine.getId()).isEmpty());
        assertNotEquals(Boolean.FALSE, isError(call(memberReadToken.value, "claim_task", Map.of("taskId", open.getId(), "version", 0))));
        assertNull(taskRepository.findById(open.getId()).orElseThrow().getAssigneeId());
    }

    /** Lớp chặn thứ hai: kể cả khi một lượt READ lọt tới máy chủ đủ tool, invoker từ chối tool ghi TRƯỚC khi nó chạy. */
    @Test
    void theInvokerRefusesAWriteToolForAReadScopeBeforeItRuns() {
        AtomicBoolean ran = new AtomicBoolean(false);
        McpTool writeTool = new McpTool() {
            public String name() { return "test_write"; }
            public String description() { return "test only"; }
            public Map<String, Object> inputSchema() { return Map.of("type", "object", "properties", Map.of()); }
            public boolean readOnly() { return false; }
            public Object call(McpCallContext context) { ran.set(true); return Map.of("ok", true); }
        };
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(member), null, List.of()));

        McpSchema.CallToolResult refused = invoker.invoke(writeTool, context(member, memberReadToken, McpTokenScope.READ),
                new McpSchema.CallToolRequest("test_write", Map.of()));
        assertEquals(Boolean.TRUE, refused.isError());
        assertEquals(MCP_WRITE_SCOPE_REQUIRED, ((Map<?, ?>) refused.structuredContent()).get("code"));
        assertFalse(ran.get());

        McpSchema.CallToolResult allowed = invoker.invoke(writeTool, context(member, memberToken, McpTokenScope.READ_WRITE),
                new McpSchema.CallToolRequest("test_write", Map.of()));
        assertEquals(Boolean.FALSE, allowed.isError());
        assertTrue(ran.get());
    }

    @Test
    void writesAreRateLimitedPerUserAcrossAllTheirTokens() throws Exception {
        Token second = token(admin, profile, McpTokenScope.READ_WRITE);
        for (int i = 0; i < WRITES_PER_MINUTE; i++) {
            Token t = i % 2 == 0 ? adminToken : second;
            assertEquals(ErrorCode.TASK_NOT_FOUND.getCode(), toolError(t.value, "unassign_task",
                    Map.of("taskId", "no-such-task-" + i, "version", 0)).get("code"), "lượt " + i);
        }
        assertEquals(ErrorCode.TOO_MANY_REQUESTS.getCode(), toolError(second.value, "unassign_task",
                Map.of("taskId", adminTask.getId(), "version", 0)).get("code"));
        assertEquals(admin.getId(), taskRepository.findById(adminTask.getId()).orElseThrow().getAssigneeId(), "lượt vượt trần không chạy");
        ok(adminToken.value, "get_task", Map.of("taskId", adminTask.getId())); // tool đọc không tính vào trần ghi
    }

    // ---- vai trò + CAS ở service ----------------------------------------------------------------------------

    @Test
    void aMemberCannotCreateOrAssignButAnAdminCan() throws Exception {
        String title = "Created by member " + tag;
        assertNotNull(toolError(memberToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", title)).get("code"));
        assertEquals(0, count(title));

        Map<String, Object> created = ok(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", "By admin " + tag,
                "assigneeId", member.getId(), "jobPriceUSD", 150));
        assertEquals(member.getId(), created.get("assigneeId"));
        assertEquals(TaskStatusCatalog.ASSIGNED, created.get("status"));
        // QA VQ-16, catalogue [ADD-11] a: MCP picks no Manager — the admin who created it is one.
        assertEquals(admin.getId(), created.get("managerId"));

        assertNotNull(toolError(memberToken.value, "assign_task", Map.of("taskId", open.getId(), "assigneeId", member.getId(), "version", 0)).get("code"));
        Map<String, Object> assigned = ok(adminToken.value, "assign_task", Map.of("taskId", open.getId(), "assigneeId", member.getId(), "version", 0));
        assertEquals(member.getId(), assigned.get("assigneeId"));
        Map<String, Object> unassigned = ok(adminToken.value, "unassign_task", Map.of("taskId", open.getId(), "version", assigned.get("version")));
        assertNull(unassigned.get("assigneeId"));
    }

    /**
     * Round A2 (owner Q6, 2026-10-12): rank grading is gone — a member is assigned through assign_task / bulk_assign and claims
     * through claim_task with no rank guard on any of the three (round E dropped the legacy grade columns, V86).
     */
    @Test
    void noRankGuard_onAssignBulkAssignOrClaim() throws Exception {
        Task second = task(ws, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, "Open 2 " + tag, false);
        Task third = task(ws, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, "Open 3 " + tag, false);

        Map<String, Object> assigned = ok(adminToken.value, "assign_task",
                Map.of("taskId", open.getId(), "assigneeId", member.getId(), "version", 0));
        assertEquals(member.getId(), assigned.get("assigneeId"));

        ok(adminToken.value, "bulk_assign", Map.of("workspaceId", ws.getId(), "assigneeId", member.getId(),
                "items", List.of(Map.of("taskId", second.getId(), "version", 0))));
        assertEquals(member.getId(), taskRepository.findById(second.getId()).orElseThrow().getAssigneeId());

        Map<String, Object> claimed = ok(memberToken.value, "claim_task", Map.of("taskId", third.getId(), "version", 0));
        assertEquals(member.getId(), claimed.get("assigneeId"));
    }

    // ---- payroll period round A (KE-HOACH-KY-LUONG §4.4) ------------------------------------------------------------

    /**
     * MCP follows the app: list_payroll_periods (any member, newest first, the default marked), create_task stamps the newest
     * OPEN period or the OPEN one it names (1604 for another), update_task / bulk_update move a task between OPEN periods, and a
     * task of a LOCKED period cannot leave Completed through update_task_status (1197).
     */
    @Test
    void payrollPeriods_followTheAppRules() throws Exception {
        xyz.hustlytasker.payroll.entity.PayrollPeriod september = period("September 2026",
                xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.OPEN, 3);
        xyz.hustlytasker.payroll.entity.PayrollPeriod october = period("October 2026",
                xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.OPEN, 2);
        xyz.hustlytasker.payroll.entity.PayrollPeriod locked = period("Locked month",
                xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.LOCKED, 1);

        Map<String, Object> listed = ok(memberToken.value, "list_payroll_periods", Map.of("workspaceId", ws.getId()));
        assertEquals(october.getId(), listed.get("defaultPeriodId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> periods = (List<Map<String, Object>>) listed.get("items");
        assertEquals(List.of("Locked month", "October 2026", "September 2026"), periods.stream().map(p -> p.get("name")).toList());
        assertEquals(List.of("LOCKED", "OPEN", "OPEN"), periods.stream().map(p -> p.get("status")).toList());
        assertEquals(List.of(false, true, false), periods.stream().map(p -> p.get("isDefault")).toList());
        // A member of another profile's workspace learns nothing.
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode(), toolError(memberToken.value, "list_payroll_periods",
                Map.of("workspaceId", UUID.randomUUID().toString())).get("code"));

        Map<String, Object> byDefault = ok(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", "P1 " + tag));
        assertEquals(october.getId(), byDefault.get("payrollPeriodId"));
        Map<String, Object> named = ok(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", "P2 " + tag,
                "payrollPeriodId", september.getId()));
        assertEquals(september.getId(), named.get("payrollPeriodId"));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN.getCode(), toolError(adminToken.value, "create_task",
                Map.of("workspaceId", ws.getId(), "title", "P3 " + tag, "payrollPeriodId", locked.getId())).get("code"));
        assertEquals(0, count("P3 " + tag));

        Map<String, Object> moved = ok(adminToken.value, "update_task", Map.of("taskId", byDefault.get("id"),
                "payrollPeriodId", september.getId(), "version", byDefault.get("version")));
        assertEquals(september.getId(), moved.get("payrollPeriodId"));
        Map<String, Object> bulk = ok(adminToken.value, "bulk_update", Map.of("workspaceId", ws.getId(),
                "payrollPeriodId", october.getId(), "items", List.of(Map.of("taskId", named.get("id"), "version", named.get("version")))));
        assertEquals(1, ((Number) bulk.get("succeeded")).intValue());
        assertEquals(october.getId(), taskRepository.findById((String) named.get("id")).orElseThrow().getPayrollPeriodId());

        // update_task_status: completing a task of a LOCKED period is refused (1197). (An AI never reopens a closed task at
        // all — 1545 comes first, whatever the period.)
        Task running = taskRepository.save(Task.builder().title("Running " + tag).workspaceId(ws.getId())
                .profileId(ws.getProfileId()).assigneeId(member.getId()).status(TaskStatusCatalog.IN_PROGRESS)
                .value(BigDecimal.TEN).payrollPeriodId(locked.getId()).isArchived(false).version(0).build());
        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode(), toolError(adminToken.value, "update_task_status",
                Map.of("taskId", running.getId(), "status", TaskStatusCatalog.COMPLETED, "version", 0)).get("code"));
        assertEquals(TaskStatusCatalog.IN_PROGRESS, taskRepository.findById(running.getId()).orElseThrow().getStatus());

        // bulk_update_status: the same, refused on its row (1197), nothing written.
        Map<String, Object> bulkStatus = ok(adminToken.value, "bulk_update_status", Map.of("workspaceId", ws.getId(),
                "status", TaskStatusCatalog.COMPLETED, "items", List.of(Map.of("taskId", running.getId(), "version", 0))));
        assertEquals(0, ((Number) bulkStatus.get("succeeded")).intValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) bulkStatus.get("results");
        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode(), ((Number) rows.get(0).get("code")).intValue());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, taskRepository.findById(running.getId()).orElseThrow().getStatus());
    }

    private xyz.hustlytasker.payroll.entity.PayrollPeriod period(String name,
                                                                xyz.hustlytasker.payroll.entity.PayrollPeriodStatus status,
                                                                int daysAgo) {
        LocalDateTime now = LocalDateTime.now();
        xyz.hustlytasker.payroll.entity.PayrollPeriod period = payrollPeriodRepository.save(
                xyz.hustlytasker.payroll.entity.PayrollPeriod.builder().workspaceId(ws.getId()).profileId(profile.getId())
                        .name(name).status(status).lockedAt(status.isLockedOrClosed() ? now : null).build());
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET \"createdAt\" = ? WHERE id = ?", now.minusDays(daysAgo), period.getId());
        return period;
    }

    @Test
    void createTaskWithTheSameIdempotencyKeyCreatesExactlyOneTask() throws Exception {
        String title = "Idempotent " + tag;
        Map<String, Object> args = Map.of("workspaceId", ws.getId(), "title", title, "idempotencyKey", "key-" + tag);
        Object first = ok(adminToken.value, "create_task", args).get("id");
        Object again = ok(adminToken.value, "create_task", args).get("id");
        assertEquals(first, again);
        assertEquals(1, count(title));

        ok(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", title, "idempotencyKey", "other-" + tag));
        assertEquals(2, count(title));
    }

    /** BG7 F1 (mutant F-6 sống sót): khoá theo USER — hai admin trùng khoá thì mỗi người một task, không ai nhận lại task người kia. */
    @Test
    void twoUsersWithTheSameIdempotencyKeyEachGetTheirOwnTask() throws Exception {
        User admin2 = user("e_adm2_" + tag);
        grant(admin2, profile, ProfileRole.ADMIN);
        join(admin2, ws, WorkspaceRole.ADMIN);
        Token admin2Token = token(admin2, profile, McpTokenScope.READ_WRITE);
        String key = "shared-" + tag;

        Object mineId = ok(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", "First " + tag, "idempotencyKey", key)).get("id");
        Map<String, Object> theirs = ok(admin2Token.value, "create_task", Map.of("workspaceId", ws.getId(), "title", "Second " + tag, "idempotencyKey", key));
        assertNotEquals(mineId, theirs.get("id"));
        assertEquals("Second " + tag, theirs.get("title"));
        assertEquals(1, count("Second " + tag));
    }

    @Test
    void aFailedCreateReleasesItsIdempotencyKey() throws Exception {
        String title = "Retry " + tag;
        String key = "retry-" + tag;
        // Lượt đầu phải hỏng BÊN TRONG createTask (đã giữ khoá): người nhận không phải thành viên. Title 501 ký tự thì schema của SDK
        // chặn trước khi tool chạy ⇒ khoá chưa từng bị giữ ⇒ ca này không chứng minh được gì (mutant W10 sống sót lượt đầu).
        toolError(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", title, "assigneeId", "no-such-user",
                "idempotencyKey", key));
        assertEquals(0, count(title));
        Map<String, Object> created = ok(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", title, "idempotencyKey", key));
        assertNull(created.get("assigneeId"));
        assertEquals(1, count(title));
    }

    @Test
    void updateTaskStatusKeepsTheMemberRulesAndTheVersionCheck() throws Exception {
        // Editor scope: someone else's task doesn't exist for a member (TASK_NOT_FOUND, like a missing id)...
        assertEquals(ErrorCode.TASK_NOT_FOUND.getCode(), toolError(memberToken.value, "update_task_status",
                Map.of("taskId", adminTask.getId(), "status", TaskStatusCatalog.REVISION, "version", 0)).get("code"));
        // ...so the "not your task" rule is met on a task the member can see but doesn't hold: one in the pool.
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE.getCode(), toolError(memberToken.value, "update_task_status",
                Map.of("taskId", open.getId(), "status", TaskStatusCatalog.IN_PROGRESS, "version", 0)).get("code"));

        Map<String, Object> started = ok(memberToken.value, "update_task_status",
                Map.of("taskId", mine.getId(), "status", TaskStatusCatalog.IN_PROGRESS, "version", 0));
        assertEquals(TaskStatusCatalog.IN_PROGRESS, started.get("status"));
        // Spec v2 §8/§14: the move is on the record as the AI's, under the token owner.
        java.util.List<xyz.hustlytasker.task.entity.TaskStatusHistory> rows =
                taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(mine.getId());
        assertEquals(1, rows.size());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.AI, rows.get(0).getTrigger());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType.AI, rows.get(0).getActorType());
        assertEquals(member.getId(), rows.get(0).getChangedByUserId());

        assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS.getCode(), toolError(memberToken.value, "update_task_status",
                Map.of("taskId", mine.getId(), "status", TaskStatusCatalog.COMPLETED, "version", started.get("version"))).get("code"));
        assertEquals(ErrorCode.TASK_VERSION_CONFLICT.getCode(), toolError(memberToken.value, "update_task_status",
                Map.of("taskId", mine.getId(), "status", TaskStatusCatalog.REVISION, "version", 0, "productLink", "https://x.example/v")).get("code"));
    }

    /**
     * Spec v2 W4 (§10, R1, R6, T4; AC40, AC42): MCP goes through the same guard as the status menu — the editor rules, the
     * T4 lock, an admin's client round only with a live link, and no reopening of closed work by an AI or in bulk.
     */
    @Test
    void updateTaskStatusAndBulkFollowTheManualMoveRules_W4() throws Exception {
        Task working = task(ws, member.getId(), TaskStatusCatalog.IN_PROGRESS, "W4 working " + tag, false);
        Task done = task(ws, member.getId(), TaskStatusCatalog.COMPLETED, "W4 done " + tag, false);

        // AC42 / R6: never the client round for an editor — A6 included.
        assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS.getCode(), toolError(memberToken.value, "update_task_status",
                Map.of("taskId", working.getId(), "status", TaskStatusCatalog.REVIEW_A6, "version", 0)).get("code"));
        // E1: from Nhận task into review only after Start.
        assertEquals(ErrorCode.TASK_START_REQUIRED.getCode(), toolError(memberToken.value, "update_task_status",
                Map.of("taskId", mine.getId(), "status", TaskStatusCatalog.REVIEW_A2, "version", 0)).get("code"));
        // An admin: A5 is a send (W3-A, §9.4) — refused while the task has no finished cut to send …
        assertEquals(ErrorCode.TASK_CLIENT_REVIEW_NOTHING_TO_SEND.getCode(), toolError(adminToken.value, "update_task_status",
                Map.of("taskId", adminTask.getId(), "status", TaskStatusCatalog.REVIEW_A5, "version", 0)).get("code"));
        // … and A6 still needs a live client link.
        assertEquals(ErrorCode.TASK_CLIENT_REVIEW_SEND_REQUIRED.getCode(), toolError(adminToken.value, "update_task_status",
                Map.of("taskId", adminTask.getId(), "status", TaskStatusCatalog.REVIEW_A6, "version", 0)).get("code"));
        // … and R1: an AI never reopens closed work, not by update_task_status, not in bulk.
        assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY.getCode(), toolError(adminToken.value, "update_task_status",
                Map.of("taskId", done.getId(), "status", TaskStatusCatalog.IN_PROGRESS, "version", 0)).get("code"));
        Map<String, Object> bulk = ok(adminToken.value, "bulk_update_status", Map.of("workspaceId", ws.getId(),
                "status", TaskStatusCatalog.IN_PROGRESS, "items", List.of(Map.of("taskId", done.getId(), "version", 0))));
        assertEquals(0, ((Number) bulk.get("succeeded")).intValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) bulk.get("results");
        assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY.getCode(), ((Number) rows.get(0).get("code")).intValue());
        assertEquals(TaskStatusCatalog.COMPLETED, taskRepository.findById(done.getId()).orElseThrow().getStatus());

        // AC40 / T4: the workspace locks editors — the AI acting for an editor changes nothing, and is told so up front.
        workspaceSettingsRepository.save(lockedForEditors(ws.getId()));
        assertEquals(ErrorCode.TASK_STATUS_LOCKED_FOR_EDITORS.getCode(), toolError(memberToken.value, "update_task_status",
                Map.of("taskId", working.getId(), "status", TaskStatusCatalog.REVIEW_A2, "version", 0)).get("code"));
        Map<String, Object> listed = ok(memberToken.value, "list_task_statuses", Map.of("workspaceId", ws.getId()));
        assertEquals(true, listed.get("statusLockedForYou"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> statuses = (List<Map<String, Object>>) listed.get("statuses");
        assertTrue(statuses.stream().noneMatch(s -> Boolean.TRUE.equals(s.get("youCanSet"))), statuses.toString());
        // Admins are never locked.
        assertEquals(TaskStatusCatalog.REVIEW_A2, ok(adminToken.value, "update_task_status",
                Map.of("taskId", adminTask.getId(), "status", TaskStatusCatalog.REVIEW_A2, "version", 0)).get("status"));
    }

    /**
     * Spec v2 §11 row 11-11 (W5-A): an AI completing a task (update_task_status, admin token) is the status menu's
     * completion — the editor gets "Task completed" with the wage, in-app + email, with the task to open.
     */
    @Test
    void completingThroughMcpSendsTheEditorTheirWage_11_11() throws Exception {
        Task review = taskRepository.save(Task.builder().title("Wage " + tag).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(member.getId()).status(TaskStatusCatalog.REVIEW_A2).value(BigDecimal.ZERO)
                .wageVND(new BigDecimal("450000")).isArchived(false).version(0).build());

        assertEquals(TaskStatusCatalog.COMPLETED, ok(adminToken.value, "update_task_status",
                Map.of("taskId", review.getId(), "status", TaskStatusCatalog.COMPLETED, "version", 0)).get("status"));

        List<xyz.hustlytasker.notification.entity.Notification> done = notificationRepository.findAll().stream()
                .filter(n -> member.getId().equals(n.getUserId()) && review.getId().equals(n.getTaskId())
                        && "Task completed".equals(n.getTitle()))
                .toList();
        assertEquals(1, done.size());
        assertTrue(done.get(0).getBody().contains("Your wage for this task: 450,000 VND."), done.get(0).getBody());
        assertNotNull(done.get(0).getEmailSentAt(), "11-11: the wage goes by email");
    }

    private static xyz.hustlytasker.tenant.entity.WorkspaceSettings lockedForEditors(String workspaceId) {
        xyz.hustlytasker.tenant.entity.WorkspaceSettings settings = xyz.hustlytasker.tenant.entity.WorkspaceSettings.defaults(workspaceId);
        settings.setLockStatusForEditors(true);
        return settings;
    }

    @Test
    void updateTaskValidatesTheRequestAndIsForAdminsOnly() throws Exception {
        Map<String, Object> updated = ok(adminToken.value, "update_task", Map.of("taskId", adminTask.getId(), "title", "Renamed " + tag, "version", 0));
        assertEquals("Renamed " + tag, updated.get("title"));
        // Quá 500 ký tự: schema của SDK chặn trước. Chỉ khoảng trắng: qua schema, bị cắt thành rỗng ⇒ chỉ Validator (@NotBlank) chặn.
        toolError(adminToken.value, "update_task", Map.of("taskId", adminTask.getId(), "title", "y".repeat(501),
                "version", updated.get("version")));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), toolError(adminToken.value, "create_task",
                Map.of("workspaceId", ws.getId(), "title", "   ")).get("code"));
        assertNotNull(toolError(memberToken.value, "update_task", Map.of("taskId", mine.getId(), "title", "Nope", "version", 0)).get("code"));
    }

    /**
     * R1 (W4 review): an AI never reopens a closed task. restore_task is gone from the catalogue, and the way around it —
     * update_task_status from Đã huỷ, Đã huỷ → Hoàn tất included — is refused (1545). The cancelled task stays archived.
     */
    @Test
    void anAiCannotRestoreACancelledTask() throws Exception {
        String list = rpc(adminToken.value, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        List<String> names = JsonPath.read(list, "$.result.tools[*].name");
        assertFalse(names.contains("restore_task"), names.toString());
        assertNotEquals(Boolean.FALSE, isError(call(adminToken.value, "restore_task",
                Map.of("taskId", cancelled.getId(), "version", 0))));

        assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY.getCode(), toolError(adminToken.value, "update_task_status",
                Map.of("taskId", cancelled.getId(), "status", TaskStatusCatalog.COMPLETED, "version", 0)).get("code"));
        Task after = taskRepository.findById(cancelled.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.CANCELLED, after.getStatus());
        assertTrue(after.getIsArchived());
    }

    /** R1/R6 (W4 review): assign_task / unassign_task / bulk_assign never reopen a Hoàn tất task nor strip its editor. */
    @Test
    void anAiCannotReassignOrUnassignACompletedTask() throws Exception {
        Task done = task(ws, member.getId(), TaskStatusCatalog.COMPLETED, "Done " + tag, false);

        assertEquals(ErrorCode.TASK_COMPLETED_REOPEN_FIRST.getCode(), toolError(adminToken.value, "assign_task",
                Map.of("taskId", done.getId(), "assigneeId", admin.getId(), "version", 0)).get("code"));
        assertEquals(ErrorCode.TASK_COMPLETED_REOPEN_FIRST.getCode(), toolError(adminToken.value, "unassign_task",
                Map.of("taskId", done.getId(), "version", 0)).get("code"));
        Map<String, Object> bulk = ok(adminToken.value, "bulk_assign", Map.of("workspaceId", ws.getId(),
                "items", List.of(Map.of("taskId", done.getId(), "version", 0))));
        assertEquals(0, ((Number) bulk.get("succeeded")).intValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) bulk.get("results");
        assertEquals(ErrorCode.TASK_COMPLETED_REOPEN_FIRST.getCode(), ((Number) rows.get(0).get("code")).intValue());

        Task after = taskRepository.findById(done.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.COMPLETED, after.getStatus());
        assertEquals(member.getId(), after.getAssigneeId());
    }

    @Test
    void claimAndReturnAlwaysActForTheCaller() throws Exception {
        toolError(memberToken.value, "claim_task", Map.of("taskId", open.getId(), "version", 0, "userId", admin.getId()));
        Map<String, Object> claimed = ok(memberToken.value, "claim_task", Map.of("taskId", open.getId(), "version", 0));
        assertEquals(member.getId(), claimed.get("assigneeId"));
        Map<String, Object> returned = ok(memberToken.value, "return_task", Map.of("taskId", open.getId(), "version", claimed.get("version")));
        assertNull(returned.get("assigneeId"));
    }

    @Test
    void bulkToolsAreCappedAtFiftyAndReportEachRow() throws Exception {
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add(Map.of("taskId", "t" + i, "version", 0));
        }
        assertEquals(MCP_BULK_LIMIT_EXCEEDED, toolError(adminToken.value, "bulk_update_status",
                Map.of("workspaceId", ws.getId(), "items", tooMany, "status", TaskStatusCatalog.REVISION)).get("code"));

        Map<String, Object> result = ok(adminToken.value, "bulk_assign", Map.of("workspaceId", ws.getId(),
                "assigneeId", member.getId(),
                "items", List.of(Map.of("taskId", open.getId(), "version", 0), Map.of("taskId", adminTask.getId(), "version", 7))));
        assertEquals(1, ((Number) result.get("succeeded")).intValue());
        assertEquals(1, ((Number) result.get("failed")).intValue());
        assertEquals(member.getId(), taskRepository.findById(open.getId()).orElseThrow().getAssigneeId());

        Map<String, Object> updated = ok(adminToken.value, "bulk_update", Map.of("workspaceId", ws.getId(), "type", "Long form",
                "items", List.of(Map.of("taskId", adminTask.getId(), "version", 0))));
        assertEquals(1, ((Number) updated.get("succeeded")).intValue());
        assertEquals("Long form", taskRepository.findById(adminTask.getId()).orElseThrow().getType());
    }

    /**
     * QA R3 VQ-05: an AI writes the same one wage figure as the app — update_task, bulk_update and create_task with only
     * {@code value} or only {@code wageVND} set both (payroll reads value, profit reads wageVND); both sent and different is
     * refused (1601) and nothing is written.
     */
    @Test
    void mcpMoneyWritesKeepValueAndWageVndOneFigure_VQ05() throws Exception {
        final int taskWageMismatch = 1601;
        Map<String, Object> updated = ok(adminToken.value, "update_task",
                Map.of("taskId", adminTask.getId(), "value", 250000, "version", 0));
        Task single = taskRepository.findById(adminTask.getId()).orElseThrow();
        assertEquals(0, new BigDecimal("250000").compareTo(single.getValue()));
        assertEquals(0, new BigDecimal("250000").compareTo(single.getWageVND()), "wageVND follows value");
        assertEquals(taskWageMismatch, toolError(adminToken.value, "update_task", Map.of("taskId", adminTask.getId(),
                "value", 1, "wageVND", 2, "version", updated.get("version"))).get("code"));
        assertEquals(single.getVersion(), taskRepository.findById(adminTask.getId()).orElseThrow().getVersion());

        Map<String, Object> bulk = ok(adminToken.value, "bulk_update", Map.of("workspaceId", ws.getId(), "wageVND", 90000,
                "items", List.of(Map.of("taskId", open.getId(), "version", 0))));
        assertEquals(1, ((Number) bulk.get("succeeded")).intValue());
        Task inBulk = taskRepository.findById(open.getId()).orElseThrow();
        assertEquals(0, new BigDecimal("90000").compareTo(inBulk.getValue()), "value follows wageVND");
        assertEquals(0, new BigDecimal("90000").compareTo(inBulk.getWageVND()));
        assertEquals(taskWageMismatch, toolError(adminToken.value, "bulk_update", Map.of("workspaceId", ws.getId(),
                "value", 1, "wageVND", 2, "items", List.of(Map.of("taskId", open.getId(), "version", 1)))).get("code"));

        String title = "Wage " + tag;
        ok(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(), "title", title, "value", 60000));
        Task created = taskRepository.findByWorkspaceId(ws.getId()).stream()
                .filter(t -> title.equals(t.getTitle())).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("60000").compareTo(created.getValue()));
        assertEquals(0, new BigDecimal("60000").compareTo(created.getWageVND()), "wageVND follows value on create");
        assertEquals(taskWageMismatch, toolError(adminToken.value, "create_task", Map.of("workspaceId", ws.getId(),
                "title", "Wage mismatch " + tag, "value", 1, "wageVND", 2)).get("code"));
        assertEquals(0, count("Wage mismatch " + tag));
    }

    @Test
    void addCommentAlwaysWritesAnInternalComment() throws Exception {
        toolError(memberToken.value, "add_comment", Map.of("taskId", mine.getId(), "body", "leak", "visibility", "CLIENT"));
        ok(memberToken.value, "add_comment", Map.of("taskId", mine.getId(), "body", "Internal note " + tag));
        List<TaskComment> comments = taskCommentRepository.findByTaskIdAndDeletedFalseOrderByCreatedAtAsc(mine.getId());
        assertEquals(1, comments.size());
        assertEquals(CommentVisibility.INTERNAL, comments.get(0).getVisibility());
        assertEquals(member.getId(), comments.get(0).getAuthorUserId());
    }

    @Test
    void setMarketplaceOpenIsForAdminsOnly() throws Exception {
        assertNotNull(toolError(memberToken.value, "set_marketplace_open", Map.of("workspaceId", ws.getId(), "open", false)).get("code"));
        assertTrue(workspaceRepository.findById(ws.getId()).orElseThrow().getMarketplaceOpen());
        ok(adminToken.value, "set_marketplace_open", Map.of("workspaceId", ws.getId(), "open", false));
        assertFalse(workspaceRepository.findById(ws.getId()).orElseThrow().getMarketplaceOpen());
    }

    @Test
    void aGracedProfileCanReadButNotWrite() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder().ownerProfileId(profile.getId())
                .planCode(PlanCode.AGENCY).status(SubscriptionStatus.EXPIRED).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(now.minusDays(31)).currentPeriodEnd(now.minusDays(1)).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(profile.getId()).addedAt(now).build());
        billingProperties.setEnforcementStart("2000-01-01T00:00:00");

        ok(adminToken.value, "get_task", Map.of("taskId", adminTask.getId()));
        assertEquals(ErrorCode.BILLING_READ_ONLY.getCode(), toolError(adminToken.value, "create_task",
                Map.of("workspaceId", ws.getId(), "title", "Grace " + tag)).get("code"));
        assertEquals(0, count("Grace " + tag));
    }

    // ---- rào profile trên tool ghi (D-BG7-6) ------------------------------------------------------------------

    @Test
    void writeToolsRefuseWorkspacesAndTasksOfAnotherProfileEvenForTheirAdmin() throws Exception {
        // admin cũng là ADMIN của wsB (profile B) ⇒ một mình service sẽ cho ghi; token của A phải bị chặn.
        Profile other = profileRepository.save(Profile.builder().name("e_pb_" + tag).build());
        Workspace wsB = workspaceRepository.save(Workspace.builder().name("e_wsB_" + tag).profileId(other.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).cycleMonth(9).cycleYear(2026).build());
        grant(admin, other, ProfileRole.ADMIN);
        join(admin, wsB, WorkspaceRole.ADMIN);
        Task taskB = task(wsB, null, TaskStatusCatalog.WAITING_FOR_ASSIGN, "B " + tag, false);
        int wsDenied = ErrorCode.WORKSPACE_ACCESS_DENIED.getCode();
        int notFound = ErrorCode.TASK_NOT_FOUND.getCode();

        assertEquals(wsDenied, toolError(adminToken.value, "create_task", Map.of("workspaceId", wsB.getId(), "title", "B new " + tag)).get("code"));
        assertEquals(wsDenied, toolError(adminToken.value, "set_marketplace_open", Map.of("workspaceId", wsB.getId(), "open", false)).get("code"));
        assertEquals(wsDenied, toolError(adminToken.value, "bulk_assign", Map.of("workspaceId", wsB.getId(), "assigneeId", admin.getId(),
                "items", List.of(Map.of("taskId", taskB.getId(), "version", 0)))).get("code"));
        assertEquals(notFound, toolError(adminToken.value, "assign_task", Map.of("taskId", taskB.getId(), "assigneeId", admin.getId(), "version", 0)).get("code"));
        assertEquals(notFound, toolError(adminToken.value, "update_task_status", Map.of("taskId", taskB.getId(), "status", TaskStatusCatalog.IN_PROGRESS, "version", 0)).get("code"));
        assertEquals(notFound, toolError(adminToken.value, "add_comment", Map.of("taskId", taskB.getId(), "body", "x")).get("code"));
        // bulk với workspace của A nhưng task của B ⇒ dòng đó lỗi, task B không đổi.
        Map<String, Object> mixed = ok(adminToken.value, "bulk_assign", Map.of("workspaceId", ws.getId(), "assigneeId", admin.getId(),
                "items", List.of(Map.of("taskId", taskB.getId(), "version", 0))));
        assertEquals(1, ((Number) mixed.get("failed")).intValue());

        Task after = taskRepository.findById(taskB.getId()).orElseThrow();
        assertNull(after.getAssigneeId());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, after.getStatus());
        assertTrue(workspaceRepository.findById(wsB.getId()).orElseThrow().getMarketplaceOpen());
        assertTrue(taskCommentRepository.findByTaskIdAndDeletedFalseOrderByCreatedAtAsc(taskB.getId()).isEmpty());
        assertEquals(0, taskRepository.findByWorkspaceId(wsB.getId()).stream().filter(t -> ("B new " + tag).equals(t.getTitle())).count());
    }

    // ---- truy vết (D-BG7-13) ----------------------------------------------------------------------------------

    @Test
    void authAuditLinesOfAnMcpWriteCarryViaMcpAndTheToken() throws Exception {
        ch.qos.logback.classic.Logger audit = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        audit.addAppender(appender);
        try {
            ok(adminToken.value, "assign_task", Map.of("taskId", open.getId(), "assigneeId", member.getId(), "version", 0));
        } finally {
            audit.detachAppender(appender);
        }
        List<ILoggingEvent> lines = appender.list.stream()
                .filter(e -> e.getFormattedMessage().contains(open.getId())).toList();
        assertFalse(lines.isEmpty(), "có dòng AUTH_AUDIT cho lượt giao");
        for (ILoggingEvent event : lines) {
            assertEquals("mcp", event.getMDCPropertyMap().get("via"), event.getFormattedMessage());
            assertEquals(adminToken.id, event.getMDCPropertyMap().get("mcpTokenId"), event.getFormattedMessage());
            assertEquals(admin.getId(), event.getMDCPropertyMap().get("userId"), event.getFormattedMessage());
        }
    }

    @Test
    void auditRowsWrittenDuringAnMcpCallAreMarkedAndOthersAreNot() {
        String viaMcp = "e2-mcp-" + tag;
        MDC.put("via", "mcp");
        MDC.put("mcpTokenId", adminToken.id);
        try {
            auditLogService.record(ws.getId(), profile.getId(), admin.getId(), "test.e2", "Test", viaMcp);
        } finally {
            MDC.remove("via");
            MDC.remove("mcpTokenId");
        }
        String viaWeb = "e2-web-" + tag;
        auditLogService.record(ws.getId(), profile.getId(), admin.getId(), "test.e2", "Test", viaWeb);

        Map<String, AuditLog> rows = new LinkedHashMap<>();
        auditLogRepository.findAll().stream().filter(r -> Set.of(viaMcp, viaWeb).contains(r.getTargetId()))
                .forEach(r -> rows.put(r.getTargetId(), r));
        String after = rows.get(viaMcp).getAfterData();
        assertNotNull(after);
        assertTrue(after.replace(" ", "").contains("\"via\":\"mcp\""), after);
        assertTrue(after.contains(adminToken.id), after);
        assertNull(rows.get(viaWeb).getAfterData(), "đường web không đổi");
    }

    // ---- mô tả tool (BG7 F3) --------------------------------------------------------------------------------------

    /** Tool trả chữ do người/khách viết (title, notes, tên, bình luận) — mô tả phải bảo AI coi đó là dữ liệu không đáng tin (D-BG7-11 (6)). */
    static final Set<String> RETURNS_PEOPLES_TEXT = Set.of("whoami", "list_my_workspaces", "list_payroll_periods", "list_members", "list_tasks", "search_tasks",
            "list_marketplace_tasks", "get_task", "get_task_activity", "get_leaderboard", "get_production_analytics", "create_task",
            "update_task", "update_task_status", "assign_task", "unassign_task", "claim_task", "return_task");
    static final int MAX_DESCRIPTION = 450;

    @Test
    void toolDescriptionsStayShortWarnAboutUntrustedTextAndListOnlyLiveStatuses() throws Exception {
        String body = rpc(adminToken.value, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        List<String> names = JsonPath.read(body, "$.result.tools[*].name");
        assertEquals(25, names.size(), names.toString()); // + list_payroll_periods (payroll period round A)
        for (String tool : names) {
            String description = JsonPath.<List<String>>read(body, "$.result.tools[?(@.name == '" + tool + "')].description").get(0);
            assertTrue(description.length() <= MAX_DESCRIPTION, tool + " dài " + description.length() + ": " + description);
            assertEquals(RETURNS_PEOPLES_TEXT.contains(tool), description.contains("untrusted"), tool + ": " + description);
        }
        // Enum status của list_tasks = đúng danh mục list_task_statuses — không có chính tả di sản "Đã hủy" (V7 đã chuẩn hoá hết).
        List<String> listTasksStatuses = JsonPath.<List<List<String>>>read(body,
                "$.result.tools[?(@.name == 'list_tasks')].inputSchema.properties.status.enum").get(0);
        List<String> catalog = JsonPath.<List<List<String>>>read(body,
                "$.result.tools[?(@.name == 'update_task_status')].inputSchema.properties.status.enum").get(0);
        assertEquals(Set.copyOf(catalog), Set.copyOf(listTasksStatuses));
        assertFalse(listTasksStatuses.contains(TaskStatusCatalog.CANCELLED_LEGACY));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private record Token(String value, String id) {
    }

    private McpTransportContext context(User user, Token token, McpTokenScope scope) {
        return McpTransportContext.create(Map.of(McpCaller.ATTRIBUTE, new McpCaller(token.id, user.getId(), user.getUsername(),
                profile.getId(), scope, LocalDateTime.now().plusDays(90))));
    }

    private long count(String title) {
        return taskRepository.findByWorkspaceId(ws.getId()).stream().filter(t -> title.equals(t.getTitle())).count();
    }

    private User user(String username) {
        return userRepository.save(User.builder().username(username).email(username + "@example.com").displayName(username)
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private void grant(User user, Profile p, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(p.getId()).role(role).build());
    }

    private void join(User user, Workspace w, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(w.getId()).role(role).build());
    }

    /**
     * W3-A (spec §9.4, item 4): an admin's A5 through MCP — update_task_status and bulk_update_status — is the same send
     * as "Approve &amp; send": the task's finished cut goes on its client link, the "awaiting client" mark is set, and the
     * history row is the AI's under the token owner. Editors never (R6, above).
     */
    @Test
    void anAdminsA5ThroughMcpSendsTheTaskToTheClient_W3A() throws Exception {
        Task single = task(ws, member.getId(), TaskStatusCatalog.REVIEW_A4, "W3 single " + tag, false);
        Task inBulk = task(ws, member.getId(), TaskStatusCatalog.REVIEW_A2, "W3 bulk " + tag, false);
        Task empty = task(ws, member.getId(), TaskStatusCatalog.REVIEW_A2, "W3 empty " + tag, false);
        readyCut(single);
        readyCut(inBulk);

        Map<String, Object> sent = ok(adminToken.value, "update_task_status",
                Map.of("taskId", single.getId(), "status", TaskStatusCatalog.REVIEW_A5, "version", 0));
        assertEquals(TaskStatusCatalog.REVIEW_A5, sent.get("status"));
        Task after = taskRepository.findById(single.getId()).orElseThrow();
        assertEquals("AWAITING", after.getClientReview());
        assertTrue(after.getProductLink() != null && after.getProductLink().contains("/r/"), after.getProductLink());
        assertTrue(shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(single.getId(), "CLIENT_BOARD").isPresent());
        java.util.List<xyz.hustlytasker.task.entity.TaskStatusHistory> rows =
                taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(single.getId());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.AI, rows.get(rows.size() - 1).getTrigger());
        assertEquals(admin.getId(), rows.get(rows.size() - 1).getChangedByUserId());

        Map<String, Object> bulk = ok(adminToken.value, "bulk_update_status", Map.of("workspaceId", ws.getId(),
                "status", TaskStatusCatalog.REVIEW_A5, "items", List.of(Map.of("taskId", inBulk.getId(), "version", 0),
                        Map.of("taskId", empty.getId(), "version", 0))));
        assertEquals(1, ((Number) bulk.get("succeeded")).intValue());
        assertEquals(TaskStatusCatalog.REVIEW_A5, taskRepository.findById(inBulk.getId()).orElseThrow().getStatus());
        assertEquals("AWAITING", taskRepository.findById(inBulk.getId()).orElseThrow().getClientReview());
        assertEquals(TaskStatusCatalog.REVIEW_A2, taskRepository.findById(empty.getId()).orElseThrow().getStatus());
    }

    /** A review cut of the task with a READY head version — what an admin's A5 sends. */
    private void readyCut(Task task) {
        xyz.hustlytasker.review.entity.ReviewFolder folder = reviewFolderRepository.save(
                xyz.hustlytasker.review.entity.ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/").depth(0)
                        .systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        xyz.hustlytasker.review.entity.ReviewAsset asset = reviewAssetRepository.save(
                xyz.hustlytasker.review.entity.ReviewAsset.builder().folderId(folder.getId()).workspaceId(ws.getId())
                        .taskId(task.getId()).name("cut_" + UUID.randomUUID())
                        .mediaKind(xyz.hustlytasker.review.entity.ReviewMediaKind.VIDEO).createdById(member.getId()).build());
        xyz.hustlytasker.review.entity.ReviewVersion head = reviewVersionRepository.save(
                xyz.hustlytasker.review.entity.ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                        .workspaceId(ws.getId()).fileName("v1.mp4").mediaKind(xyz.hustlytasker.review.entity.ReviewMediaKind.VIDEO)
                        .mimeType("video/mp4").sizeBytes(1024L)
                        .pipelineStatus(xyz.hustlytasker.review.entity.ReviewPipelineStatus.READY)
                        .reviewState(xyz.hustlytasker.review.entity.ReviewState.AWAITING_REVIEW).uploaderId(member.getId()).build());
        asset.setCurrentVersionId(head.getId());
        reviewAssetRepository.save(asset);
    }

    private Task task(Workspace w, String assigneeId, String status, String title, boolean archived) {
        return taskRepository.save(Task.builder().title(title).workspaceId(w.getId()).profileId(w.getProfileId())
                .assigneeId(assigneeId).status(status).value(BigDecimal.ZERO)
                .isArchived(archived).version(0).build());
    }

    private Token token(User user, Profile p, McpTokenScope scope) {
        String token = McpTokens.generate();
        McpAccessToken row = tokenRepository.save(McpAccessToken.builder().userId(user.getId()).profileId(p.getId()).name("e")
                .tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(scope)
                .sessionVersion(user.getSessionVersion()).createdAt(LocalDateTime.now().minusMinutes(1))
                .expiresAt(LocalDateTime.now().plusDays(90)).build());
        return new Token(token, row.getId());
    }

    private String rpc(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/mcp").header("Authorization", "Bearer " + token).content(body)
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", "application/json, text/event-stream"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private String call(String token, String tool, Map<String, Object> arguments) throws Exception {
        return rpc(token, jsonMapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 9, "method", "tools/call",
                "params", Map.of("name", tool, "arguments", arguments))));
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
}
