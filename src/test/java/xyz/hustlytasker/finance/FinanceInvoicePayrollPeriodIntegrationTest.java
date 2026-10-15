package xyz.hustlytasker.finance;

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
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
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
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Payroll period round B (KE-HOACH-KY-LUONG §2.5/§4.6, V85) — invoices by period over HTTP, real Postgres.
 *
 * <ul>
 *   <li>{@code GET …/finance/unbilled-tasks?periodId=}: absent or {@code all} = every period, {@code none} = tasks without one, an id = that
 *       period; another workspace's period (or an unknown id) = 404/1603;</li>
 *   <li>{@code CreateInvoiceRequest.payrollPeriodId}: every task must be in it (1608 from the preview and create, nothing
 *       written); the claim itself refuses a task outside the period; another workspace's period = 1603; a CLOSED period is
 *       billed too;</li>
 *   <li>without a period the invoice gets the one period all its tasks share, else none;</li>
 *   <li>{@code GET …/finance/invoices?periodId=} filters the same way; void keeps the period;</li>
 *   <li>the FK RESTRICT of V85: a period named by an invoice cannot be deleted (1609), and a hard-deleted workspace still goes
 *       (finance's listener runs before payroll's).</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class FinanceInvoicePayrollPeriodIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


    private static final int PERIOD_NOT_FOUND = 1603;
    private static final int TASK_PERIOD_MISMATCH = 1608;
    private static final int PERIOD_NOT_EMPTY = 1609;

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
    @Autowired BillingProfileRepository billingProfileRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired WorkspaceService workspaceService;
    @Autowired JdbcTemplate jdbc;

    // ---- the unbilled list -----------------------------------------------------------------------------------------

    @Test
    void theUnbilledListFiltersByPeriod_none_orNothing_andNamesEachTasksPeriod() throws Exception {
        Tenant t = tenant("unb");
        String oct = period(t, "October 2026", "OPEN");
        String sep = period(t, "September 2026", "CLOSED");
        String a = task(t, oct);
        String b = task(t, oct);
        String c = task(t, sep);
        String d = task(t, null);

        assertEquals(Set.of(a, b, c, d), ids(unbilled(t, null)), "no periodId = every period, as before");
        assertEquals(Set.of(a, b, c, d), ids(unbilled(t, "ALL")), "'all' (any case) = every period, the reports' word");
        assertEquals(Set.of(a, b), ids(unbilled(t, oct)));
        assertEquals(Set.of(c), ids(unbilled(t, sep)), "a CLOSED period's tasks are still billable");
        assertEquals(Set.of(d), ids(unbilled(t, "none")));
        assertEquals(Set.of(d), ids(unbilled(t, "NONE")), "the keyword ignores case, like the task list filter");

        JsonNode rowA = row(unbilled(t, null), a);
        assertEquals(oct, rowA.path("payrollPeriodId").asString());
        assertEquals("October 2026", rowA.path("payrollPeriodName").asString());
        JsonNode rowD = row(unbilled(t, null), d);
        assertTrue(rowD.path("payrollPeriodId").isNull());
        assertTrue(rowD.path("payrollPeriodName").isNull());
    }

    @Test
    void theUnbilledList_anotherWorkspacesPeriodOrAnUnknownId_is1603() throws Exception {
        Tenant t = tenant("unb_foreign");
        Tenant other = tenant("unb_other");
        String theirs = period(other, "October 2026", "OPEN");
        task(t, null);

        expectError(get(unbilledUrl(t, theirs)), t, 404, PERIOD_NOT_FOUND);
        expectError(get(unbilledUrl(t, UUID.randomUUID().toString())), t, 404, PERIOD_NOT_FOUND);
    }

    // ---- create / preview with a period --------------------------------------------------------------------------------

    @Test
    void createWithAPeriod_allTasksInIt_stampsTheInvoiceAndNamesIt() throws Exception {
        Tenant t = tenant("create_ok");
        String oct = period(t, "October 2026", "OPEN");
        String a = task(t, oct);
        String b = task(t, oct);

        JsonNode preview = call(post(ws(t) + "/finance/invoice-preview").content(body(t, List.of(a, b), oct, "0")), t);
        assertEquals(oct, preview.path("payrollPeriodId").asString());
        assertEquals("October 2026", preview.path("payrollPeriodName").asString());

        JsonNode invoice = call(post(ws(t) + "/finance/invoices").content(body(t, List.of(a, b), oct, "0")), t);
        assertEquals(oct, invoice.path("payrollPeriodId").asString());
        assertEquals("October 2026", invoice.path("payrollPeriodName").asString());
        assertEquals(oct, invoicePeriodInDb(invoice.path("id").asString()));
        assertEquals(InvoiceTaskStatus.INVOICED, reload(a).getInvoiceStatus());
        assertEquals(InvoiceTaskStatus.INVOICED, reload(b).getInvoiceStatus());
    }

    @Test
    void createWithAPeriod_oneTaskOfAnotherPeriodOrWithoutOne_is1608_andNothingIsWritten() throws Exception {
        Tenant t = tenant("create_1608");
        String oct = period(t, "October 2026", "OPEN");
        String sep = period(t, "September 2026", "OPEN");
        String a = task(t, oct);
        String c = task(t, sep);
        String d = task(t, null);

        for (String outsider : List.of(c, d)) {
            expectError(post(ws(t) + "/finance/invoice-preview").content(body(t, List.of(a, outsider), oct, "0")), t,
                    400, TASK_PERIOD_MISMATCH);
            expectError(post(ws(t) + "/finance/invoices").content(body(t, List.of(a, outsider), oct, "10")), t,
                    400, TASK_PERIOD_MISMATCH);
            assertEquals(InvoiceTaskStatus.UNBILLED, reload(outsider).getInvoiceStatus());
        }
        assertEquals(InvoiceTaskStatus.UNBILLED, reload(a).getInvoiceStatus(), "all or nothing");
        assertNull(reload(a).getInvoiceId());
        assertEquals(0L, invoiceCount(t), "no invoice row");
        assertEquals(0, new BigDecimal("50").compareTo(depositOf(t)), "no deposit taken");
    }

    @Test
    void theAtomicClaimItselfRefusesATaskOutsideThePeriod() throws Exception {
        Tenant t = tenant("claim");
        String oct = period(t, "October 2026", "OPEN");
        String sep = period(t, "September 2026", "OPEN");
        String a = task(t, oct);
        String c = task(t, sep);
        String d = task(t, null);
        String b = task(t, oct);
        String invoiceId = call(post(ws(t) + "/finance/invoices").content(body(t, List.of(a), oct, "0")), t)
                .path("id").asString();

        // Straight to the last write, past every pre-check: only a task still in the period is claimed.
        assertEquals(0, taskRepository.claimUnbilledTasksForInvoiceInPeriod(List.of(c, d), t.ws.getId(), invoiceId, oct));
        assertEquals(InvoiceTaskStatus.UNBILLED, reload(c).getInvoiceStatus());
        assertEquals(InvoiceTaskStatus.UNBILLED, reload(d).getInvoiceStatus());
        assertEquals(1, taskRepository.claimUnbilledTasksForInvoiceInPeriod(List.of(b, c), t.ws.getId(), invoiceId, oct),
                "the task of the period is claimed, the other one is not");
        assertEquals(InvoiceTaskStatus.UNBILLED, reload(c).getInvoiceStatus());
    }

    @Test
    void anotherWorkspacesPeriod_is1603_forThePreviewAndCreate_andNothingIsWritten() throws Exception {
        Tenant t = tenant("create_foreign");
        Tenant other = tenant("create_other");
        String theirs = period(other, "October 2026", "OPEN");
        String a = task(t, null);

        expectError(post(ws(t) + "/finance/invoice-preview").content(body(t, List.of(a), theirs, "0")), t, 404,
                PERIOD_NOT_FOUND);
        expectError(post(ws(t) + "/finance/invoices").content(body(t, List.of(a), theirs, "10")), t, 404,
                PERIOD_NOT_FOUND);
        assertEquals(InvoiceTaskStatus.UNBILLED, reload(a).getInvoiceStatus());
        assertEquals(0L, invoiceCount(t));
        assertEquals(0, new BigDecimal("50").compareTo(depositOf(t)));
    }

    @Test
    void aClosedPeriodIsBilledToo() throws Exception {
        Tenant t = tenant("closed");
        String sep = period(t, "September 2026", "CLOSED");
        String c = task(t, sep);

        JsonNode invoice = call(post(ws(t) + "/finance/invoices").content(body(t, List.of(c), sep, "0")), t);
        assertEquals(sep, invoice.path("payrollPeriodId").asString());
        assertEquals(InvoiceTaskStatus.INVOICED, reload(c).getInvoiceStatus());
    }

    // ---- create without a period, the list filter, void -----------------------------------------------------------------

    @Test
    void withoutAPeriod_theInvoiceGetsThePeriodItsTasksShare_elseNone_andTheListFiltersByPeriod() throws Exception {
        Tenant t = tenant("implicit");
        String oct = period(t, "October 2026", "OPEN");
        String sep = period(t, "September 2026", "LOCKED");
        String inOct1 = task(t, oct);
        String inOct2 = task(t, oct);
        String inSep = task(t, sep);
        String mixedOct = task(t, oct);
        String mixedSep = task(t, sep);
        String noPeriod = task(t, null);
        String halfNone = task(t, null);
        String halfOct = task(t, oct);

        String invOct = create(t, List.of(inOct1, inOct2));
        String invSep = create(t, List.of(inSep));
        String invMixed = create(t, List.of(mixedOct, mixedSep));
        String invNone = create(t, List.of(noPeriod));
        String invHalf = create(t, List.of(halfNone, halfOct));

        assertEquals(oct, invoicePeriodInDb(invOct), "all tasks share October");
        assertEquals(sep, invoicePeriodInDb(invSep));
        assertNull(invoicePeriodInDb(invMixed), "two periods");
        assertNull(invoicePeriodInDb(invNone), "no period");
        assertNull(invoicePeriodInDb(invHalf), "one task without a period");

        assertEquals(Set.of(invOct, invSep, invMixed, invNone, invHalf), ids(invoices(t, null)));
        assertEquals(Set.of(invOct), ids(invoices(t, oct)));
        assertEquals(Set.of(invSep), ids(invoices(t, sep)));
        assertEquals(Set.of(invMixed, invNone, invHalf), ids(invoices(t, "none")));
        assertEquals(Set.of(invOct, invSep, invMixed, invNone, invHalf), ids(invoices(t, "all")));
        JsonNode octRow = row(invoices(t, null), invOct);
        assertEquals(oct, octRow.path("payrollPeriodId").asString());
        assertEquals("October 2026", octRow.path("payrollPeriodName").asString());
        assertTrue(row(invoices(t, null), invNone).path("payrollPeriodName").isNull());

        Tenant other = tenant("implicit_other");
        expectError(get(ws(t) + "/finance/invoices?clientId=" + t.clientId + "&periodId=" + period(other, "X", "OPEN")),
                t, 404, PERIOD_NOT_FOUND);
    }

    @Test
    void voidKeepsTheInvoicesPeriod_andReleasesItsTasks() throws Exception {
        Tenant t = tenant("void");
        String oct = period(t, "October 2026", "OPEN");
        String a = task(t, oct);
        String invoiceId = call(post(ws(t) + "/finance/invoices").content(body(t, List.of(a), oct, "0")), t)
                .path("id").asString();

        JsonNode voided = call(post(ws(t) + "/finance/invoices/" + invoiceId + "/void"), t);
        assertEquals("VOID", voided.path("status").asString());
        assertEquals(oct, voided.path("payrollPeriodId").asString());
        assertEquals("October 2026", voided.path("payrollPeriodName").asString());
        assertEquals(oct, invoicePeriodInDb(invoiceId));
        assertEquals(InvoiceTaskStatus.UNBILLED, reload(a).getInvoiceStatus());
    }

    // ---- V85's FK RESTRICT --------------------------------------------------------------------------------------------

    @Test
    void aPeriodNamedByAnInvoiceCannotBeDeleted_1609() throws Exception {
        Tenant t = tenant("del");
        String oct = period(t, "October 2026", "OPEN");
        String nov = period(t, "November 2026", "OPEN");
        String a = task(t, nov);
        call(post(ws(t) + "/finance/invoices").content(body(t, List.of(a), nov, "0")), t);
        // The task moves on to October: November holds no task, only the invoice that names it.
        jdbc.update("UPDATE \"Task\" SET \"payrollPeriodId\" = ? WHERE id = ?", oct, a);

        expectError(delete(ws(t) + "/payroll/periods/" + nov), t, 400, PERIOD_NOT_EMPTY);
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM \"PayrollPeriod\" WHERE id = ?", Long.class, nov));
    }

    @Test
    void aHardDeletedWorkspaceGoes_evenWhenItsInvoicesNameItsPeriods() {
        Tenant t = tenant("hard");
        String oct = period(t, "October 2026", "CLOSED");
        String a = task(t, oct);
        String invoiceId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", \"subtotalAmount\", "
                        + "\"totalDue\", status, \"billingSnapshot\", \"workspaceId\", \"profileId\", \"payrollPeriodId\", "
                        + "\"updatedAt\") VALUES (?, ?, ?, ?, 10, 10, 'SENT', '{}'::jsonb, ?, ?, ?, now())",
                invoiceId, "INV-HARD-" + invoiceId.substring(0, 8), t.clientId, t.admin.getId(), t.ws.getId(),
                t.profile.getId(), oct);
        jdbc.update("UPDATE \"Task\" SET \"invoiceId\" = ?, \"invoiceStatus\" = 'INVOICED' WHERE id = ?", invoiceId, a);
        jdbc.update("UPDATE \"Workspace\" SET status = 'SOFT_DELETED', \"deletedAt\" = ?, \"hardDeleteAfter\" = ? WHERE id = ?",
                LocalDateTime.now().minusDays(31), LocalDateTime.now().minusDays(1), t.ws.getId());

        workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(workspaceRepository.findById(t.ws.getId()).isEmpty(), "the invoice's period FK must not block the delete");
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM \"Invoice\" WHERE id = ?", Long.class, invoiceId));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM \"PayrollPeriod\" WHERE id = ?", Long.class, oct));
    }

    // ---- fixture -------------------------------------------------------------------------------------------------------

    record Tenant(Profile profile, Workspace ws, User admin, String bearer, Integer clientId, String billingProfileId) {
    }

    private Tenant tenant(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Profile profile = profileRepository.save(Profile.builder().name("KB_" + tag + "_" + suffix).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("KBWS_" + tag + "_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("kb_" + tag + "_" + suffix)
                .email("kb_" + tag + "_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0)
                .emailVerified(true).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId())
                .role(WorkspaceRole.ADMIN).build()));
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        BillingProfile bp = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("ABC").bankName("VCB").accountNumber("123").currency("USD")
                .profileId(profile.getId()).build());
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', 50, now()) RETURNING id",
                Integer.class, "KBClient_" + suffix, profile.getId());
        String bearer = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        return new Tenant(profile, ws, admin, bearer, clientId, bp.getId());
    }

    private String period(Tenant t, String name, String status) {
        String id = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO \"PayrollPeriod\" (id, \"workspaceId\", \"profileId\", name, status, \"lockedAt\", \"closedAt\", "
                        + "\"createdAt\", \"updatedAt\") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, t.ws.getId(), t.profile.getId(), name, status, "OPEN".equals(status) ? null : now,
                "CLOSED".equals(status) ? now : null, now, now);
        return id;
    }

    private String task(Tenant t, String periodId) {
        return taskRepository.save(Task.builder().title("KB task " + UUID.randomUUID()).workspaceId(t.ws.getId())
                .profileId(t.profile.getId()).clientId(t.clientId).status(TaskStatusCatalog.COMPLETED)
                .completedAt(LocalDateTime.now()).jobPriceUSD(new BigDecimal("10")).value(new BigDecimal("100"))
                .payrollPeriodId(periodId).invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false)
                .version(0).build()).getId();
    }

    private String create(Tenant t, List<String> taskIds) throws Exception {
        return call(post(ws(t) + "/finance/invoices").content(body(t, taskIds, null, "0")), t).path("id").asString();
    }

    private String body(Tenant t, List<String> taskIds, String periodId, String deposit) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("clientId", t.clientId);
        body.put("taskIds", taskIds);
        body.put("billingProfileId", t.billingProfileId);
        body.put("requestedDepositDeduction", new BigDecimal(deposit));
        if (periodId != null) {
            body.put("payrollPeriodId", periodId);
        }
        return objectMapper.writeValueAsString(body);
    }

    private static String ws(Tenant t) {
        return "/api/v1/workspaces/" + t.ws.getId();
    }

    private static String unbilledUrl(Tenant t, String periodId) {
        return ws(t) + "/finance/unbilled-tasks?clientId=" + t.clientId + (periodId == null ? "" : "&periodId=" + periodId);
    }

    private JsonNode unbilled(Tenant t, String periodId) throws Exception {
        return call(get(unbilledUrl(t, periodId)), t);
    }

    private JsonNode invoices(Tenant t, String periodId) throws Exception {
        return call(get(ws(t) + "/finance/invoices?clientId=" + t.clientId + (periodId == null ? "" : "&periodId=" + periodId)), t);
    }

    private Task reload(String taskId) {
        return taskRepository.findById(taskId).orElseThrow();
    }

    private String invoicePeriodInDb(String invoiceId) {
        return jdbc.queryForObject("SELECT \"payrollPeriodId\" FROM \"Invoice\" WHERE id = ?", String.class, invoiceId);
    }

    private long invoiceCount(Tenant t) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Invoice\" WHERE \"clientId\" = ?", Long.class, t.clientId);
    }

    private BigDecimal depositOf(Tenant t) {
        return jdbc.queryForObject("SELECT \"depositBalance\" FROM \"Client\" WHERE id = ?", BigDecimal.class, t.clientId);
    }

    private static Set<String> ids(JsonNode array) {
        Set<String> out = new HashSet<>();
        for (JsonNode n : array) {
            out.add(n.path("id").asString());
        }
        return out;
    }

    private static JsonNode row(JsonNode array, String id) {
        List<String> seen = new ArrayList<>();
        for (JsonNode n : array) {
            if (id.equals(n.path("id").asString())) {
                return n;
            }
            seen.add(n.path("id").asString());
        }
        throw new AssertionError(id + " not in " + seen);
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Tenant t) throws Exception {
        MvcResult result = mockMvc.perform(request.with(csrf()).header("Authorization", t.bearer).contentType("application/json"))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(200, result.getResponse().getStatus(), body);
        return objectMapper.readTree(body).path("data");
    }

    private void expectError(MockHttpServletRequestBuilder request, Tenant t, int httpStatus, int code) throws Exception {
        MvcResult result = mockMvc.perform(request.with(csrf()).header("Authorization", t.bearer).contentType("application/json"))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(httpStatus, result.getResponse().getStatus(), body);
        assertEquals(code, objectMapper.readTree(body).path("code").asInt(), body);
    }
}
