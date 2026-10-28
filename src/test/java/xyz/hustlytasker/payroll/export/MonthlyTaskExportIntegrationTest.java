package xyz.hustlytasker.payroll.export;

import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.Row;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.crm.entity.Project;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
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

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BG5 — {@code GET /api/v1/workspaces/{ws}/tasks/export/monthly.xlsx}: guard workspace ADMIN, cổng {@code PAYROLL_EXPORT}
 * (Studio ⇒ 1272 khi cưỡng chế), lọc tháng theo múi VN (deadline → createdAt → toàn bộ), tháng suy từ tên workspace, 1359/400,
 * file đọc lại được với Client Path / Project / Assignee đúng, audit {@code task.exported}. Lượt đỏ: mọi route 404.
 */
class MonthlyTaskExportIntegrationTest extends AbstractIntegrationTest {
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired ProjectRepository projectRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    @AfterEach
    void restore() {
        billingProperties.setEnforcementStart("");
    }

    @Test
    void agencyAdminGetsTheWorkbookFilteredByDeadlineMonthInVietnamTime() throws Exception {
        Tenant t = tenant("bg5_ok", "Tháng 9/2026");
        seedSubscription(t.profile(), PlanCode.AGENCY);
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        Client parent = client(t, "ACME");
        Client child = client(t, "ACME Retail", parent.getId());
        Project project = projectRepository.save(Project.builder().name("Q4 launch").clientId(child.getId())
                .workspaceId(t.ws()).profileId(t.profile().getId()).createdAt(LocalDateTime.now()).build());
        User editor = newUser("bg5_editor", "Editor Nine");
        // 2026-09-30T17:30Z = 2026-10-01 00:30 VN ⇒ KHÔNG thuộc tháng 9 theo múi VN (đúng matchesVietnamMonth hệ cũ).
        task(t, "Rơi sang tháng 10 theo giờ VN", LocalDateTime.of(2026, 9, 30, 17, 30), null, null, null);
        // 2026-08-31T17:30Z = 2026-09-01 00:30 VN ⇒ thuộc tháng 9.
        task(t, "Đầu tháng 9 theo giờ VN", LocalDateTime.of(2026, 8, 31, 17, 30), child.getId(), project.getId(), editor.getId());
        task(t, "Giữa tháng 9", LocalDateTime.of(2026, 9, 15, 3, 0), null, null, null);

        MvcResult result = export(t.admin(), t.ws(), "2026-09")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, XLSX))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store"))
                .andReturn();

        String disposition = result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION);
        assertTrue(disposition.startsWith("attachment;"), disposition);
        assertTrue(disposition.contains("_2026-09_backup.xlsx"), disposition);
        List<Row> rows = readSheet(result.getResponse().getContentAsByteArray(), "Tasks");
        assertEquals(3, rows.size(), "header + 2 task có deadline trong tháng 9 giờ VN");
        Row first = rows.get(1);
        assertEquals("Đầu tháng 9 theo giờ VN", first.getCellAsString(2).orElse(""));
        assertEquals("ACME --> ACME Retail", first.getCellAsString(3).orElse(""), "Client Path cha --> con");
        assertEquals("Q4 launch", first.getCellAsString(4).orElse(""));
        assertEquals(editor.getUsername() + " (Editor Nine)", first.getCellAsString(5).orElse(""));
        assertEquals("01/09/2026 00:30", first.getCellAsString(8).orElse(""), "deadline in theo giờ VN");
        List<Row> summary = readSheet(result.getResponse().getContentAsByteArray(), "Summary");
        assertEquals("deadline", value(summary, "Filter Basis"));
        assertEquals(1, auditLogRepository.findByWorkspaceIdAndTargetTypeAndTargetIdOrderByCreatedAtAsc(
                t.ws(), "Workspace", t.ws()).stream().filter(a -> "task.exported".equals(a.getAction())).count());
    }

    /**
     * V103 (deadline time zones): the workbook is written in the REQUESTER's zone, named in the headers; the month filter
     * counts in that zone; an all-day deadline is its date only.
     */
    @Test
    void theWorkbookIsInTheRequestersZone_namedInTheHeaders() throws Exception {
        Tenant t = tenant("bg5_tz", "Velox TZ");
        seedSubscription(t.profile(), PlanCode.AGENCY);
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        User admin = t.admin();
        admin.setTimeZone("Europe/London");
        userRepository.save(admin);
        // 2026-09-30T23:30Z = 01 Oct 00:30 in London (BST) ⇒ October for this requester.
        task(t, "October in London", LocalDateTime.of(2026, 9, 30, 23, 30), null, null, null);
        // 2026-09-30T22:30Z = 30 Sep 23:30 in London ⇒ September (in Vietnam it is already 1 Oct).
        task(t, "September in London", LocalDateTime.of(2026, 9, 30, 22, 30), null, null, null);
        // An all-day Vietnam deadline on 15 Sep: the date only, whatever the requester's zone.
        Task allDay = task(t, "All day 15 Sep", LocalDateTime.of(2026, 9, 15, 16, 59, 59), null, null, null);
        allDay.setDeadlineAllDay(true);
        allDay.setDeadlineTimeZone("Asia/Ho_Chi_Minh");
        taskRepository.save(allDay);

        MvcResult result = export(admin, t.ws(), "2026-09").andExpect(status().isOk()).andReturn();
        List<Row> rows = readSheet(result.getResponse().getContentAsByteArray(), "Tasks");
        assertEquals("Deadline (Europe/London)", rows.get(0).getCellAsString(8).orElse(""));
        assertEquals("Created (Europe/London)", rows.get(0).getCellAsString(13).orElse(""));
        assertEquals(List.of("All day 15 Sep", "September in London"), titles(result));
        assertEquals("15/09/2026", rows.get(1).getCellAsString(8).orElse(""));
        assertEquals("30/09/2026 23:30", rows.get(2).getCellAsString(8).orElse(""));
        List<Row> summary = readSheet(result.getResponse().getContentAsByteArray(), "Summary");
        assertTrue(summary.stream().anyMatch(r -> "Exported At (Europe/London)".equals(r.getCellAsString(0).orElse(""))));
    }

    /**
     * Round B (kb-analytics, 2026-10-13; replaces "missing month is read from the workspace name, otherwise 1359"): a workspace
     * is no longer a month. With no parameter and no payroll period, the export holds every task of the workspace (Filter Basis
     * {@code workspace}) — the name "Velox 9/2026" is not read any more, and 1359 is never returned.
     */
    @Test
    void noParameterAndNoPeriodExportsTheWholeWorkspace_theNameIsNoLongerReadAsAMonth() throws Exception {
        Tenant named = tenant("bg5_name", "Velox 9/2026");
        task(named, "in September", LocalDateTime.of(2026, 9, 10, 3, 0), null, null, null);
        task(named, "in October", LocalDateTime.of(2026, 10, 10, 3, 0), null, null, null);
        MvcResult result = export(named.admin(), named.ws(), null).andExpect(status().isOk()).andReturn();
        byte[] bytes = result.getResponse().getContentAsByteArray();
        assertEquals(3, readSheet(bytes, "Tasks").size(), "header + both tasks: no month filter any more");
        assertEquals("workspace", value(readSheet(bytes, "Summary"), "Filter Basis"));
        assertEquals("Whole workspace", value(readSheet(bytes, "Summary"), "Payroll Period"));
        assertTrue(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION).contains("_all-tasks_backup.xlsx"));

        Tenant unnamed = tenant("bg5_noname", "Velox chung");
        export(unnamed.admin(), unnamed.ws(), null).andExpect(status().isOk());
    }

    /**
     * Round B: {@code periodId} replaces {@code month} — every task of that period (archived and cancelled included, a backup),
     * nothing of another period or without one. Without a parameter: the newest OPEN period; none open ⇒ the newest
     * LOCKED/CLOSED; {@code periodId=all} ⇒ the whole workspace.
     */
    @Test
    void periodIdExportsExactlyThatPeriodsTasks_andTheDefaultIsTheNewestOpenThenTheNewestClosed() throws Exception {
        Tenant t = tenant("rb_exp", "Velox");
        PayrollPeriod september = period(t, "September 2026", PayrollPeriodStatus.CLOSED, 40);
        PayrollPeriod october = period(t, "October 2026", PayrollPeriodStatus.OPEN, 10);
        Task sepDone = task(t, "sep done", null, null, null, null);
        Task octDone = task(t, "oct done", null, null, null, null);
        Task octArchived = task(t, "oct archived", null, null, null, null);
        task(t, "no period", null, null, null, null);
        label(sepDone, september);
        label(octDone, october);
        label(octArchived, october);
        jdbcTemplate.update("UPDATE \"Task\" SET \"isArchived\" = true WHERE id = ?", octArchived.getId());

        MvcResult explicit = exportPeriod(t.admin(), t.ws(), september.getId()).andExpect(status().isOk()).andReturn();
        assertEquals(List.of("sep done"), titles(explicit));
        List<Row> summary = readSheet(explicit.getResponse().getContentAsByteArray(), "Summary");
        assertEquals("September 2026", value(summary, "Payroll Period"));
        assertEquals("payroll-period", value(summary, "Filter Basis"));
        assertEquals(september.getId(), value(summary, "Payroll Period ID"));
        assertEquals("CLOSED", value(summary, "Payroll Period Status"));
        assertTrue(explicit.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION).contains("_September_2026_backup.xlsx"));

        // Default = the newest OPEN period (October), archived/cancelled included.
        MvcResult byDefault = export(t.admin(), t.ws(), null).andExpect(status().isOk()).andReturn();
        assertEquals(java.util.Set.of("oct done", "oct archived"), new java.util.HashSet<>(titles(byDefault)));
        // No OPEN period left ⇒ the newest LOCKED/CLOSED one (October, closed after September was created).
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET status = 'CLOSED', \"lockedAt\" = now(), \"closedAt\" = now() "
                + "WHERE id = ?", october.getId());
        assertEquals(java.util.Set.of("oct done", "oct archived"),
                new java.util.HashSet<>(titles(export(t.admin(), t.ws(), null).andExpect(status().isOk()).andReturn())));
        // periodId=all ⇒ every task of the workspace.
        assertEquals(4, titles(exportPeriod(t.admin(), t.ws(), "all").andExpect(status().isOk()).andReturn()).size());
    }

    /** Round B: another workspace's period (or an unknown id) is 404 / 1603 and exports nothing; month + periodId is 400. */
    @Test
    void aForeignPeriodIs1603_andMonthWithPeriodIdIs400() throws Exception {
        Tenant mine = tenant("rb_exp_a", "A");
        Tenant other = tenant("rb_exp_b", "B");
        PayrollPeriod foreign = period(other, "October 2026", PayrollPeriodStatus.OPEN, 1);
        Task secret = task(other, "secret of B", null, null, null, null);
        label(secret, foreign);

        exportPeriod(mine.admin(), mine.ws(), foreign.getId())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1603));
        exportPeriod(mine.admin(), mine.ws(), UUID.randomUUID().toString())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1603));
        // The owner of the period cannot be probed by a stranger either: access check first (1103, 403).
        exportPeriod(mine.admin(), other.ws(), foreign.getId()).andExpect(status().isForbidden());

        PayrollPeriod own = period(mine, "October 2026", PayrollPeriodStatus.OPEN, 1);
        mockMvc.perform(get("/api/v1/workspaces/" + mine.ws() + "/tasks/export/monthly.xlsx")
                        .header("Authorization", bearer(mine.admin()))
                        .param("periodId", own.getId()).param("month", "2026-10"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aBadMonthIs400AndAWorkspaceWithNoDeadlineInMonthFallsBackToCreatedAtThenEverything() throws Exception {
        Tenant t = tenant("bg5_fallback", "WS");
        export(t.admin(), t.ws(), "2026-13").andExpect(status().isBadRequest());

        task(t, "không deadline", null, null, null, null);
        MvcResult result = export(t.admin(), t.ws(), "2030-01").andExpect(status().isOk()).andReturn();
        assertEquals("workspace-fallback", value(readSheet(result.getResponse().getContentAsByteArray(), "Summary"), "Filter Basis"));
    }

    @Test
    void memberIsForbiddenAndStudioIsGatedWhenEnforced() throws Exception {
        Tenant t = tenant("bg5_gate", "WS 9/2026");
        User member = newUser("bg5_member", null);
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(t.ws()).role(WorkspaceRole.MEMBER).build()));
        export(member, t.ws(), "2026-09").andExpect(status().isForbidden());

        seedSubscription(t.profile(), PlanCode.STUDIO);
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        export(t.admin(), t.ws(), "2026-09")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1272));
    }

    /**
     * OC F1 (BG6) — D-OC-6: agency được white-label (trước mốc thu phí: mọi agency) nhận file đứng tên chính mình —
     * tiêu đề Summary lẫn metadata trong gói zip ({@code docProps/*.xml}) không còn chữ HustlyTasker.
     */
    @Test
    void aWhiteLabelledAgencysWorkbookCarriesItsOwnNameNotHustlyTasker() throws Exception {
        Tenant t = tenant("f1_brand", "WS");
        task(t, "x", null, null, null, null);
        byte[] bytes = export(t.admin(), t.ws(), "2030-01").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        List<Row> summary = readSheet(bytes, "Summary");
        assertEquals(t.profile().getName() + " - MONTHLY TASK BACKUP", summary.get(0).getCellAsString(0).orElse(""));
        // ZipFile, không ZipInputStream: fastexcel ghi entry kèm data descriptor, ZipInputStream của JDK đọc sai kích thước.
        java.nio.file.Path xlsx = java.nio.file.Files.createTempFile("f1-brand", ".xlsx");
        try {
            java.nio.file.Files.write(xlsx, bytes);
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(xlsx.toFile())) {
                for (java.util.zip.ZipEntry e : java.util.Collections.list(zip.entries())) {
                    String part = new String(zip.getInputStream(e).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    assertTrue(!part.toLowerCase(java.util.Locale.ROOT).contains("hustly"),
                            e.getName() + " còn chữ HustlyTasker");
                }
            }
        } finally {
            java.nio.file.Files.deleteIfExists(xlsx);
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private record Tenant(Profile profile, Workspace workspace, User admin) {
        String ws() {
            return workspace.getId();
        }
    }

    private ResultActions export(User caller, String ws, String month) throws Exception {
        var req = get("/api/v1/workspaces/" + ws + "/tasks/export/monthly.xlsx")
                .header("Authorization", bearer(caller));
        if (month != null) {
            req = req.param("month", month);
        }
        return mockMvc.perform(req);
    }

    private ResultActions exportPeriod(User caller, String ws, String periodId) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + ws + "/tasks/export/monthly.xlsx")
                .header("Authorization", bearer(caller)).param("periodId", periodId));
    }

    private String bearer(User caller) {
        return "Bearer " + jwtUtil.generateAccessToken(caller.getId(), caller.getRole().name(), caller.getSessionVersion());
    }

    /** A payroll period created {@code daysAgo} days ago ("newest" = greatest createdAt). */
    private PayrollPeriod period(Tenant t, String name, PayrollPeriodStatus status, int daysAgo) {
        LocalDateTime now = LocalDateTime.now();
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(t.ws())
                .profileId(t.profile().getId()).name(name).status(status)
                .lockedAt(status == PayrollPeriodStatus.OPEN ? null : now)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null).build());
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET \"createdAt\" = ? WHERE id = ?", now.minusDays(daysAgo), period.getId());
        return period;
    }

    /** {@code Task.payrollPeriodId} is updatable=false on the entity — set it the way V80 / the JPQL CAS do, in SQL. */
    private void label(Task task, PayrollPeriod period) {
        jdbcTemplate.update("UPDATE \"Task\" SET \"payrollPeriodId\" = ? WHERE id = ?", period.getId(), task.getId());
    }

    private static List<String> titles(MvcResult result) throws Exception {
        List<Row> rows = readSheet(result.getResponse().getContentAsByteArray(), "Tasks");
        return rows.subList(1, rows.size()).stream().map(r -> r.getCellAsString(2).orElse("")).toList();
    }

    private Tenant tenant(String tag, String workspaceName) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(workspaceName)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser(tag + "_admin", null);
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        return new Tenant(profile, ws, admin);
    }

    private User newUser(String tag, String nickname) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).nickname(nickname).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private void seedSubscription(Profile profile, PlanCode plan) {
        LocalDateTime now = LocalDateTime.now();
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profile.getId()).planCode(plan).status(SubscriptionStatus.ACTIVE).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(now.minusDays(5)).currentPeriodEnd(now.plusDays(25)).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profile.getId()).addedAt(now).build());
    }

    private Client client(Tenant t, String name) {
        return client(t, name, null);
    }

    private Client client(Tenant t, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name).profileId(t.profile().getId()).status("ACTIVE").parentId(parentId)
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task task(Tenant t, String title, LocalDateTime deadline, Integer clientId, Integer projectId, String assigneeId) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(t.ws()).profileId(t.profile().getId())
                .deadline(deadline).clientId(clientId).projectId(projectId).assigneeId(assigneeId)
                .status("Hoàn tất").value(new BigDecimal("1518000")).wageVND(new BigDecimal("1500000")).jobPriceUSD(new BigDecimal("60"))
                .isArchived(false).version(0).build());
    }

    private static List<Row> readSheet(byte[] bytes, String name) throws Exception {
        try (ReadableWorkbook wb = new ReadableWorkbook(new ByteArrayInputStream(bytes))) {
            return wb.findSheet(name).orElseThrow().read();
        }
    }

    private static String value(List<Row> summary, String key) {
        return summary.stream().filter(r -> key.equals(r.getCellAsString(0).orElse("")))
                .findFirst().map(r -> r.getCellAsString(1).orElse("")).orElseThrow();
    }
}
