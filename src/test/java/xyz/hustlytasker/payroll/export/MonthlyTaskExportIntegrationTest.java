package xyz.hustlytasker.payroll.export;

import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.Row;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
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
import xyz.hustlytasker.portal.repository.AuditLogRepository;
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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class MonthlyTaskExportIntegrationTest {

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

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

    @MockitoBean JavaMailSender javaMailSender;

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

    @Test
    void missingMonthIsReadFromTheWorkspaceNameOtherwise1359() throws Exception {
        Tenant named = tenant("bg5_name", "Velox 9/2026");
        task(named, "x", LocalDateTime.of(2026, 9, 10, 3, 0), null, null, null);
        export(named.admin(), named.ws(), null).andExpect(status().isOk());

        Tenant unnamed = tenant("bg5_noname", "Velox chung");
        export(unnamed.admin(), unnamed.ws(), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1359));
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
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(t.ws()).role(WorkspaceRole.MEMBER).build());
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
                .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(caller.getId(), caller.getRole().name(), caller.getSessionVersion()));
        if (month != null) {
            req = req.param("month", month);
        }
        return mockMvc.perform(req);
    }

    private Tenant tenant(String tag, String workspaceName) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(workspaceName)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser(tag + "_admin", null);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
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
                .isArchived(false).isPenalized(false).version(0).build());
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
