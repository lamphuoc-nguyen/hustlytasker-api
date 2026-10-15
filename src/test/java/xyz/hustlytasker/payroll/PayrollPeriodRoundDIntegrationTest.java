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
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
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
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Payroll period rounds D and E — on a real Postgres through MockMvc:
 * <ul>
 *   <li>round E (owner Q1=B of 2026-10-13, replaces round D's decision-1 enforcement and its 1610): a task's payroll period
 *       and its client invoice are independent. An invoiced task (non-VOID invoice of period P) moves to Q by PATCH and by
 *       bulk/period, and Close of P moves an invoiced unfinished task to the target; the invoice keeps naming P, keeps its
 *       lines, its claim on the task, its totals and status; the task is paid where it is now (Q's Lock snapshot holds it, P's
 *       does not); P's invoices no longer offer it (unbilled list, 1608 on preview and create), and the invoice still voids
 *       normally;</li>
 *   <li>the money review findings: a made-up change undone since is listed (CHANGE_UNDONE); My pay of an OPEN period counts
 *       the adjustments; a period with only adjustments can be locked and paid; a task cannot be completed by an editor inside
 *       a CLOSED period outside its snapshot, and such a task may leave the CLOSED period for an open one;</li>
 *   <li>the permission review findings: the unpaid-pay pre-check is not wider than Remove (1338) and shows amounts only to a
 *       Profile ADMIN (also in the DELETE response); the period list's money likewise; the Salary page guard gives a stranger
 *       the same 1103 for a real suspended workspace and a random id.</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollPeriodRoundDIntegrationTest {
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
    @Autowired BillingProfileRepository billingProfileRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired PayrollPeriodItemRepository payrollPeriodItemRepository;

    // ======================================== round E (owner Q1=B of 2026-10-13): a task's period and its invoice are independent

    @Test
    void roundE_anInvoicedTaskChangesPeriod_byPatchAndBulk_theInvoiceKeepsItsPeriodTasksAndTotals_andQPaysIt() throws Exception {
        Agency a = agency("ke_e1");
        Billing b = billing(a);
        PayrollPeriod oct = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        PayrollPeriod nov = period(a, "November 2026", PayrollPeriodStatus.OPEN);
        Task byPatch = billableTask(a, b, oct, TaskStatusCatalog.REVISION, "100000", "10");
        Task byBulk = billableTask(a, b, oct, TaskStatusCatalog.REVISION, "200000", "20");
        Task stays = billableTask(a, b, oct, TaskStatusCatalog.COMPLETED, "50000", "5");
        JsonNode invoice = createInvoice(a, b, oct, byPatch, byBulk);
        String invoiceId = invoice.get("id").asString();
        assertEquals(oct.getId(), invoice.get("payrollPeriodId").asString());
        assertAmount("30", invoice.get("subtotalAmount"));

        ok(movePeriod(a, byPatch, nov));
        JsonNode bulk = data(mockMvc.perform(withAdmin(post("/api/v1/workspaces/" + a.ws().getId() + "/tasks/bulk/period"), a)
                .contentType("application/json").content(json(Map.of("payrollPeriodId", nov.getId(),
                        "items", List.of(Map.of("taskId", byBulk.getId(), "version", fresh(byBulk).getVersion())))))).andReturn(), 200);
        assertEquals(1, bulk.get("succeeded").asInt(), bulk.toString());
        assertEquals(nov.getId(), fresh(byPatch).getPayrollPeriodId());
        assertEquals(nov.getId(), fresh(byBulk).getPayrollPeriodId());

        // The invoice is untouched: its period, its lines, its claim on both tasks, its totals and status.
        assertInvoiceUnchanged(a, b, invoice, oct, byPatch, byBulk);
        assertTrue(ids(invoices(a, b, nov.getId())).isEmpty(), "the invoice does not follow its tasks to November");

        // The editor is paid where the task is now: November's snapshot holds it, October's does not.
        ok(moveStatus(a, byPatch, TaskStatusCatalog.COMPLETED));
        assertEquals(1, data(lock(a, oct), 200).get("snapshotTaskCount").asInt());
        assertEquals(List.of(stays.getId()), snapshotTaskIds(a, oct));
        assertEquals(1, data(lock(a, nov), 200).get("snapshotTaskCount").asInt());
        assertEquals(List.of(byPatch.getId()), snapshotTaskIds(a, nov));
        assertInvoiceUnchanged(a, b, invoice, oct, byPatch, byBulk);
        assertEquals(invoiceId, fresh(byPatch).getInvoiceId());
    }

    @Test
    void roundE_close_movesAnInvoicedUnfinishedTaskToTheTarget_theInvoiceIsUnchanged_andTheTargetPaysIt() throws Exception {
        Agency a = agency("ke_e2");
        Billing b = billing(a);
        PayrollPeriod sep = period(a, "September 2026", PayrollPeriodStatus.LOCKED);
        PayrollPeriod oct = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        Task paid = snapshotTask(a, sep, a.editor(), "100000");
        Task unfinished = billableTask(a, b, sep, TaskStatusCatalog.REVISION, "300000", "30");
        Task free = task(a, sep, a.editor(), TaskStatusCatalog.IN_PROGRESS, "50000");
        Task cancelled = task(a, sep, a.editor(), TaskStatusCatalog.CANCELLED, "70000");
        JsonNode invoice = createInvoice(a, b, sep, unfinished);

        JsonNode page = data(detail(a, sep), 200);
        assertEquals(2, page.get("unfinishedTaskCount").asInt(), page.toString());
        assertNull(page.get("invoicedUnfinishedTasks"), "round D's list is gone");

        JsonNode closed = data(close(a, sep, oct), 200);
        assertEquals(2, closed.get("movedTaskCount").asInt(), closed.toString());
        assertEquals(1, closed.get("detachedTaskCount").asInt(), closed.toString());
        assertEquals("CLOSED", closed.get("period").get("status").asString());
        assertEquals(oct.getId(), fresh(unfinished).getPayrollPeriodId());
        assertEquals(oct.getId(), fresh(free).getPayrollPeriodId());
        assertEquals(sep.getId(), fresh(paid).getPayrollPeriodId());
        assertNull(fresh(cancelled).getPayrollPeriodId(), "cancelled tasks keep the A2 behaviour: they leave the period");
        assertInvoiceUnchanged(a, b, invoice, sep, unfinished);

        // Completed in October, it is paid by October's snapshot; September's never held it.
        ok(moveStatus(a, unfinished, TaskStatusCatalog.COMPLETED));
        assertEquals(1, data(lock(a, oct), 200).get("snapshotTaskCount").asInt());
        assertEquals(List.of(unfinished.getId()), snapshotTaskIds(a, oct));
        assertEquals(List.of(paid.getId()), snapshotTaskIds(a, sep));
        assertInvoiceUnchanged(a, b, invoice, sep, unfinished);
    }

    @Test
    void roundE_aMovedTask_isNoLongerOfferedToItsOldPeriodsInvoices_1608_andItsInvoiceStillVoidsNormally() throws Exception {
        Agency a = agency("ke_e3");
        Billing b = billing(a);
        PayrollPeriod oct = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        PayrollPeriod nov = period(a, "November 2026", PayrollPeriodStatus.OPEN);
        Task t = billableTask(a, b, oct, TaskStatusCatalog.COMPLETED, "100000", "10");
        JsonNode invoice = createInvoice(a, b, oct, t);
        ok(movePeriod(a, t, nov));

        // Void works on an invoice whose task sits in another period: the task is released and stays in November.
        JsonNode voided = data(mockMvc.perform(withAdmin(post(financeBase(a) + "/invoices/" + invoice.get("id").asString()
                + "/void"), a)).andReturn(), 200);
        assertEquals("VOID", voided.get("status").asString());
        assertEquals(oct.getId(), voided.get("payrollPeriodId").asString());
        assertEquals(InvoiceTaskStatus.UNBILLED, fresh(t).getInvoiceStatus());
        assertEquals(nov.getId(), fresh(t).getPayrollPeriodId());

        // October's invoices no longer offer it (1608 still guards the preview and create); November's do.
        assertFalse(ids(unbilled(a, b, oct.getId())).contains(t.getId()));
        assertTrue(ids(unbilled(a, b, nov.getId())).contains(t.getId()));
        assertCode(mockMvc.perform(withAdmin(post(financeBase(a) + "/invoice-preview"), a).contentType("application/json")
                .content(invoiceBody(b, oct, t))).andReturn(), 400, 1608);
        assertCode(mockMvc.perform(withAdmin(post(financeBase(a) + "/invoices"), a).contentType("application/json")
                .content(invoiceBody(b, oct, t))).andReturn(), 400, 1608);
        assertEquals(nov.getId(), createInvoice(a, b, nov, t).get("payrollPeriodId").asString());
    }

    // ============================================================================================ money review findings

    @Test
    void discrepancies_aMadeUpChangeThatWasUndone_isListedWithItsAdjustment_andCounted() throws Exception {
        Agency a = agency("kd_d4");
        PayrollPeriod sep = period(a, "September 2026", PayrollPeriodStatus.CLOSED);
        PayrollPeriod oct = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        Task t = snapshotTask(a, sep, a.editor(), "300000");

        ok(moveStatus(a, t, TaskStatusCatalog.REVISION));
        JsonNode change = data(discrepancies(a, sep), 200).get("discrepancies").get(0);
        data(adjust(a, oct, a.editor().getId(), "-300000", "reopened after close", change.get("itemId").asString()), 200);
        ok(moveStatus(a, t, TaskStatusCatalog.COMPLETED));

        JsonNode found = data(discrepancies(a, sep), 200);
        assertEquals(1, found.get("count").asInt(), found.toString());
        JsonNode row = found.get("discrepancies").get(0);
        assertEquals("[\"CHANGE_UNDONE\"]", row.get("kinds").toString());
        assertAmount("300000", row.get("deltaVnd"));
        assertAmount("-300000", row.get("adjustment").get("valueVnd"));
        assertEquals("October 2026", row.get("adjustment").get("periodName").asString());
        assertEquals(1, data(detail(a, sep), 200).get("discrepancyCount").asInt());
    }

    @Test
    void myPay_openPeriod_countsTheAdjustmentTheSalaryPageCounts() throws Exception {
        Agency a = agency("kd_d5");
        PayrollPeriod oct = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        task(a, oct, a.editor(), TaskStatusCatalog.COMPLETED, "1000000");
        data(adjust(a, oct, a.editor().getId(), "-200000", "one cut redone for free", null), 200);

        assertAmount("800000", editorRow(data(detail(a, oct), 200), a.editor().getId()).get("base"));
        JsonNode mine = data(mockMvc.perform(get("/api/v1/workspaces/" + a.ws().getId() + "/payroll/me/pending")
                .param("periodId", oct.getId()).header("Authorization", bearer(a.editor()))).andReturn(), 200);
        assertAmount("800000", mine.get("approvedRevenue"));
        assertAmount("800000", mine.get("approvedPayout"));
        assertEquals(1, mine.get("approvedTaskCount").asInt());
    }

    @Test
    void lock_aPeriodWithOnlyAnAdjustment_locksAndPays() throws Exception {
        Agency a = agency("kd_d6");
        PayrollPeriod sep = period(a, "September 2026", PayrollPeriodStatus.CLOSED);
        PayrollPeriod oct = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        snapshotTask(a, sep, a.editor(), "100000");
        String item = payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(a.ws().getId(), sep.getId(),
                PayrollPeriodItemKind.TASK).get(0).getId();
        data(adjust(a, oct, a.editor().getId(), "150000", "raise agreed", item), 200);

        JsonNode locked = data(mockMvc.perform(withAdmin(post(base(a, oct) + "/bonus"), a)).andReturn(), 200);
        assertEquals("LOCKED", locked.get("period").get("status").asString());
        assertEquals(0, locked.get("snapshotTaskCount").asInt());
        JsonNode paid = data(pay(a, oct, a.editor().getId()), 200);
        assertAmount("150000", paid.get("computedBase"));
        assertAmount("150000", paid.get("totalAmount"));
    }

    @Test
    void closedPeriod_anEditorsTaskOutsideTheSnapshot_cannotBeCompletedThere_butMayMoveToAnOpenPeriod() throws Exception {
        Agency a = agency("kd_d7");
        PayrollPeriod sep = period(a, "September 2026", PayrollPeriodStatus.CLOSED);
        PayrollPeriod oct = period(a, "October 2026", PayrollPeriodStatus.OPEN);
        Task snap = snapshotTask(a, sep, a.editor(), "100000");
        // Close KEEPS a Completed task without an editor (PayrollCloseRule).
        Task u = taskRepository.save(Task.builder().title("U_" + UUID.randomUUID()).workspaceId(a.ws().getId())
                .profileId(a.profile().getId()).payrollPeriodId(sep.getId()).status(TaskStatusCatalog.COMPLETED)
                .value(new BigDecimal("500000")).wageVND(new BigDecimal("500000")).isArchived(false)
                .version(0).build());

        ok(moveStatus(a, u, TaskStatusCatalog.CANCELLED));
        ok(restoreTask(a, u));
        ok(assignTo(a, u, a.editor()));
        assertCode(moveStatus(a, u, TaskStatusCatalog.COMPLETED), 400, 1197);
        assertEquals(sep.getId(), fresh(u).getPayrollPeriodId());

        ok(movePeriod(a, u, oct));
        assertEquals(oct.getId(), fresh(u).getPayrollPeriodId());
        ok(moveStatus(a, u, TaskStatusCatalog.COMPLETED));
        assertEquals(1, editorRow(data(detail(a, oct), 200), a.editor().getId()).get("taskCount").asInt());

        // A snapshotted task never leaves its CLOSED period; reopened, it may be completed there again (its snapshot pays it).
        assertCode(movePeriod(a, snap, oct), 400, 1604);
        ok(moveStatus(a, snap, TaskStatusCatalog.REVISION));
        ok(moveStatus(a, snap, TaskStatusCatalog.COMPLETED));
    }

    // ====================================================================================== permission review findings

    @Test
    void unpaidPay_notWiderThanRemove_andAmountsOnlyForAProfileAdmin() throws Exception {
        Perms f = perms("kd_d8");
        PayrollPeriod oct = period(f.profile(), f.ws(), "October 2026", PayrollPeriodStatus.OPEN);
        task(f.profile(), f.ws(), oct, f.owner(), TaskStatusCatalog.COMPLETED, "1000");
        task(f.profile(), f.ws(), oct, f.editor(), TaskStatusCatalog.COMPLETED, "400");
        String ws = "/api/v1/workspaces/" + f.ws().getId();

        assertCode(mockMvc.perform(get(ws + "/members/" + f.owner().getId() + "/unpaid-pay")
                .header("Authorization", bearer(f.wsAdmin()))).andReturn(), 403, 1338);

        JsonNode masked = data(mockMvc.perform(get(ws + "/members/" + f.editor().getId() + "/unpaid-pay")
                .header("Authorization", bearer(f.wsAdmin()))).andReturn(), 200);
        assertTrue(masked.get("hasUnpaidPay").asBoolean(), masked.toString());
        assertEquals(1, masked.get("taskCount").asInt());
        assertTrue(masked.get("amountVnd").isNull(), masked.toString());
        assertTrue(masked.get("periods").get(0).get("amountVnd").isNull(), masked.toString());

        JsonNode full = data(mockMvc.perform(get(ws + "/members/" + f.editor().getId() + "/unpaid-pay")
                .header("Authorization", bearer(f.owner()))).andReturn(), 200);
        assertAmount("400", full.get("amountVnd"));
        assertAmount("400", full.get("periods").get(0).get("amountVnd"));

        JsonNode removed = data(mockMvc.perform(delete(ws + "/members/" + f.editor().getId()).with(csrf())
                .header("Authorization", bearer(f.wsAdmin()))).andReturn(), 200);
        assertTrue(removed.get("unpaidPay").get("hasUnpaidPay").asBoolean(), removed.toString());
        assertTrue(removed.get("unpaidPay").get("amountVnd").isNull(), removed.toString());
    }

    @Test
    void periodList_moneyOnlyForAProfileAdmin_countsForWorkspaceAdmins() throws Exception {
        Perms f = perms("kd_d9");
        PayrollPeriod oct = period(f.profile(), f.ws(), "October 2026", PayrollPeriodStatus.OPEN);
        task(f.profile(), f.ws(), oct, f.editor(), TaskStatusCatalog.COMPLETED, "1000");
        String url = "/api/v1/workspaces/" + f.ws().getId() + "/payroll/periods";

        JsonNode asWsAdmin = data(mockMvc.perform(get(url).header("Authorization", bearer(f.wsAdmin()))).andReturn(), 200);
        assertTrue(asWsAdmin.get("periods").get(0).get("payTotalVnd").isNull(), asWsAdmin.toString());
        assertTrue(asWsAdmin.get("periods").get(0).get("bonusTotalVnd").isNull(), asWsAdmin.toString());
        assertEquals(1, asWsAdmin.get("periods").get(0).get("completedTaskCount").asInt());
        assertFalse(asWsAdmin.get("tasksWithoutPeriodCount").isNull(), "a count, not money: workspace admins keep it");

        JsonNode asOwner = data(mockMvc.perform(get(url).header("Authorization", bearer(f.owner()))).andReturn(), 200);
        assertAmount("1000", asOwner.get("periods").get(0).get("payTotalVnd"));
    }

    @Test
    void salaryPage_aStrangerGetsTheSame1103_forASuspendedWorkspaceAndARandomId() throws Exception {
        Perms victim = perms("kd_d10");
        victim.ws().setStatus(WorkspaceStatus.SUSPENDED);
        workspaceRepository.save(victim.ws());
        User intruder = user("kd_d10_intruder");
        String someId = UUID.randomUUID().toString();

        MvcResult foreign = mockMvc.perform(get("/api/v1/workspaces/" + victim.ws().getId() + "/payroll/periods/" + someId)
                .header("Authorization", bearer(intruder))).andReturn();
        MvcResult random = mockMvc.perform(get("/api/v1/workspaces/" + UUID.randomUUID() + "/payroll/periods/" + someId)
                .header("Authorization", bearer(intruder))).andReturn();
        MvcResult foreignChanges = mockMvc.perform(get("/api/v1/workspaces/" + victim.ws().getId() + "/payroll/periods/"
                + someId + "/discrepancies").header("Authorization", bearer(intruder))).andReturn();
        assertCode(foreign, 403, 1103);
        assertCode(random, 403, 1103);
        assertCode(foreignChanges, 403, 1103);
        assertEquals(stripTrace(random.getResponse().getContentAsString()), stripTrace(foreign.getResponse().getContentAsString()));

        // The owner of that workspace is told it is not active.
        assertCode(mockMvc.perform(get("/api/v1/workspaces/" + victim.ws().getId() + "/payroll/periods/" + someId)
                .header("Authorization", bearer(victim.owner()))).andReturn(), 400, 1109);
    }

    // ========================================================================================================= fixtures

    /** admin = workspace ADMIN + Profile ADMIN; editor = MEMBER. */
    private record Agency(Profile profile, Workspace ws, User admin, User editor) {
    }

    /** owner = workspace OWNER + Profile OWNER; wsAdmin = workspace ADMIN without any Profile access; editor = MEMBER. */
    private record Perms(Profile profile, Workspace ws, User owner, User wsAdmin, User editor) {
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

    private Perms perms(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User owner = user(tag + "_owner");
        member(ws, owner, WorkspaceRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId())
                .role(ProfileRole.OWNER).build());
        User wsAdmin = user(tag + "_wsadmin");
        member(ws, wsAdmin, WorkspaceRole.ADMIN);
        User editor = user(tag + "_editor");
        member(ws, editor, WorkspaceRole.MEMBER);
        return new Perms(profile, ws, owner, wsAdmin, editor);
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
        return period(a.profile(), a.ws(), name, status);
    }

    private PayrollPeriod period(Profile profile, Workspace ws, String name, PayrollPeriodStatus status) {
        LocalDateTime now = LocalDateTime.now();
        return payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId()).profileId(profile.getId())
                .name(name).status(status)
                .lockedAt(status.isLockedOrClosed() ? now : null)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null)
                .build());
    }

    private Task task(Agency a, PayrollPeriod period, User assignee, String status, String value) {
        return task(a.profile(), a.ws(), period, assignee, status, value);
    }

    private Task task(Profile profile, Workspace ws, PayrollPeriod period, User assignee, String status, String value) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(ws.getId())
                .profileId(profile.getId()).payrollPeriodId(period != null ? period.getId() : null)
                .assigneeId(assignee.getId()).status(status).value(new BigDecimal(value)).wageVND(new BigDecimal(value))
                .isArchived(false).version(0).build());
    }

    /** A Completed task of {@code period} and its snapshot row, as the Lock would have written it. */
    private Task snapshotTask(Agency a, PayrollPeriod period, User assignee, String value) {
        Task task = task(a, period, assignee, TaskStatusCatalog.COMPLETED, value);
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId()).workspaceId(a.ws().getId())
                .kind(PayrollPeriodItemKind.TASK).taskId(task.getId()).assigneeId(assignee.getId())
                .valueVnd(new BigDecimal(value)).title(task.getTitle()).completedAt(LocalDateTime.now()).build());
        return task;
    }

    /** The agency's billing profile and an ACTIVE client (no deposit), as the finance tests make them. */
    private record Billing(Integer clientId, String billingProfileId) {
    }

    private Billing billing(Agency a) {
        BillingProfile bp = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("ABC").bankName("VCB").accountNumber("123").currency("USD")
                .profileId(a.profile().getId()).build());
        Integer clientId = jdbcTemplate.queryForObject("INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", "
                + "\"updatedAt\") VALUES (?, ?, 'ACTIVE', 0, now()) RETURNING id", Integer.class,
                "ke_client_" + UUID.randomUUID().toString().substring(0, 8), a.profile().getId());
        return new Billing(clientId, bp.getId());
    }

    /** A task of {@code b}'s client that an invoice can bill (unbilled, priced), assigned to the agency's editor. */
    private Task billableTask(Agency a, Billing b, PayrollPeriod period, String status, String value, String priceUsd) {
        return taskRepository.save(Task.builder().title("KE_" + UUID.randomUUID()).workspaceId(a.ws().getId())
                .profileId(a.profile().getId()).clientId(b.clientId()).payrollPeriodId(period.getId())
                .assigneeId(a.editor().getId()).status(status).value(new BigDecimal(value)).wageVND(new BigDecimal(value))
                .jobPriceUSD(new BigDecimal(priceUsd)).invoiceStatus(InvoiceTaskStatus.UNBILLED)
                .completedAt(TaskStatusCatalog.COMPLETED.equals(status) ? LocalDateTime.now() : null)
                .isArchived(false).version(0).build());
    }

    /** The snapshot's TASK rows of {@code period}, by task id. */
    private List<String> snapshotTaskIds(Agency a, PayrollPeriod period) {
        return payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(a.ws().getId(), period.getId(),
                PayrollPeriodItemKind.TASK).stream().map(PayrollPeriodItem::getTaskId).sorted().toList();
    }

    /**
     * The invoice as {@link #createInvoice} returned it is still the same: it names {@code period} (column and list), is listed
     * under that period with the same status and totals, its lines name exactly {@code tasks}, and every one of them is still
     * claimed by it.
     */
    private void assertInvoiceUnchanged(Agency a, Billing b, JsonNode created, PayrollPeriod period, Task... tasks)
            throws Exception {
        String id = created.get("id").asString();
        assertEquals(period.getId(), jdbcTemplate.queryForObject("SELECT \"payrollPeriodId\" FROM \"Invoice\" WHERE id = ?",
                String.class, id));
        JsonNode listed = row(invoices(a, b, period.getId()), id);
        assertEquals(period.getId(), listed.get("payrollPeriodId").asString());
        assertEquals(created.get("status").asString(), listed.get("status").asString());
        assertEquals(0, created.get("subtotalAmount").decimalValue().compareTo(listed.get("subtotalAmount").decimalValue()),
                listed.toString());
        assertEquals(0, created.get("totalDue").decimalValue().compareTo(listed.get("totalDue").decimalValue()), listed.toString());
        Set<String> expected = new HashSet<>(Arrays.stream(tasks).map(Task::getId).toList());
        assertEquals(expected, new HashSet<>(jdbcTemplate.queryForList(
                "SELECT \"taskId\" FROM \"InvoiceItem\" WHERE \"invoiceId\" = ?", String.class, id)));
        for (Task t : tasks) {
            Task now = fresh(t);
            assertEquals(id, now.getInvoiceId(), "still claimed by the invoice");
            assertEquals(InvoiceTaskStatus.INVOICED, now.getInvoiceStatus());
        }
    }

    private Task fresh(Task t) {
        return taskRepository.findById(t.getId()).orElseThrow();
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

    private MvcResult moveStatus(Agency a, Task t, String status) throws Exception {
        return mockMvc.perform(withAdmin(patch("/api/v1/tasks/" + t.getId() + "/status"), a).contentType("application/json")
                .content(json(Map.of("status", status, "version", fresh(t).getVersion())))).andReturn();
    }

    private MvcResult assignTo(Agency a, Task t, User u) throws Exception {
        return mockMvc.perform(withAdmin(patch("/api/v1/tasks/" + t.getId() + "/assignee"), a).contentType("application/json")
                .content(json(Map.of("assigneeId", u.getId(), "version", fresh(t).getVersion())))).andReturn();
    }

    private MvcResult restoreTask(Agency a, Task t) throws Exception {
        return mockMvc.perform(withAdmin(post("/api/v1/tasks/" + t.getId() + "/restore")
                .param("version", String.valueOf(fresh(t).getVersion())), a)).andReturn();
    }

    private MvcResult movePeriod(Agency a, Task t, PayrollPeriod p) throws Exception {
        return mockMvc.perform(withAdmin(patch("/api/v1/tasks/" + t.getId()), a).contentType("application/json")
                .content(json(Map.of("payrollPeriodId", p.getId(), "version", fresh(t).getVersion())))).andReturn();
    }

    private static String financeBase(Agency a) {
        return "/api/v1/workspaces/" + a.ws().getId() + "/finance";
    }

    private String invoiceBody(Billing b, PayrollPeriod period, Task... tasks) {
        Map<String, Object> body = new HashMap<>();
        body.put("clientId", b.clientId());
        body.put("taskIds", Arrays.stream(tasks).map(Task::getId).toList());
        body.put("billingProfileId", b.billingProfileId());
        body.put("requestedDepositDeduction", BigDecimal.ZERO);
        body.put("payrollPeriodId", period.getId());
        return json(body);
    }

    /** {@code POST …/finance/invoices} for {@code period} (the round B path), as the client sheet sends it. */
    private JsonNode createInvoice(Agency a, Billing b, PayrollPeriod period, Task... tasks) throws Exception {
        return data(mockMvc.perform(withAdmin(post(financeBase(a) + "/invoices"), a).contentType("application/json")
                .content(invoiceBody(b, period, tasks))).andReturn(), 200);
    }

    private JsonNode invoices(Agency a, Billing b, String periodId) throws Exception {
        return data(mockMvc.perform(get(financeBase(a) + "/invoices").param("clientId", String.valueOf(b.clientId()))
                .param("periodId", periodId).header("Authorization", bearer(a.admin()))).andReturn(), 200);
    }

    private JsonNode unbilled(Agency a, Billing b, String periodId) throws Exception {
        return data(mockMvc.perform(get(financeBase(a) + "/unbilled-tasks").param("clientId", String.valueOf(b.clientId()))
                .param("periodId", periodId).header("Authorization", bearer(a.admin()))).andReturn(), 200);
    }

    private MvcResult lock(Agency a, PayrollPeriod period) throws Exception {
        return mockMvc.perform(withAdmin(post(base(a, period) + "/bonus"), a)).andReturn();
    }

    private MvcResult close(Agency a, PayrollPeriod period, PayrollPeriod target) throws Exception {
        return mockMvc.perform(withAdmin(post(base(a, period) + "/close"), a).contentType("application/json")
                .content(json(Map.of("reviewed", true, "moveUnfinishedTo", target.getId())))).andReturn();
    }

    private MvcResult pay(Agency a, PayrollPeriod period, String userId) throws Exception {
        return mockMvc.perform(withAdmin(post(base(a, period) + "/payments"), a).contentType("application/json")
                .content(json(Map.of("userId", userId)))).andReturn();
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

    private static void ok(MvcResult r) throws Exception {
        assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
    }

    private void assertCode(MvcResult result, int httpStatus, int code) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertEquals(httpStatus, result.getResponse().getStatus(), content);
        assertEquals(code, objectMapper.readTree(content).get("code").asInt(), content);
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

    private static Set<String> ids(JsonNode array) {
        Set<String> out = new HashSet<>();
        for (JsonNode n : array) {
            out.add(n.get("id").asString());
        }
        return out;
    }

    private static JsonNode row(JsonNode array, String id) {
        for (JsonNode n : array) {
            if (id.equals(n.get("id").asString())) {
                return n;
            }
        }
        throw new AssertionError(id + " not in " + array);
    }

    /** The error body without its per-request traceId. */
    private static String stripTrace(String body) {
        return body.replaceAll(",?\"traceId\":\"[^\"]*\"", "");
    }
}
