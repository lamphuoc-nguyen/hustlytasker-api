package xyz.hustlytasker.payroll;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec v2 §4 / Q4 / §9.2 (W5-B, Q4b backend), carried over to payroll periods (round A, plan §2.6) —
 * {@code GET /api/v1/workspaces/{id}/payroll/me/pending}: a member reads their OWN pay of a period (default: the newest OPEN
 * one), with the tasks in Quá hạn left out of the pending figure and counted separately; the admin Salary page of the period
 * carries the same two figures per editor. An editor can never read another member's figures (no "whose" parameter, and the
 * page that lists everyone stays admin-only); a stranger gets the generic denial, byte-identical to a random id.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollMyPendingPayIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;

    private record Agency(Workspace ws, PayrollPeriod period, User admin, User editorA, User editorB) {
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private void join(Workspace ws, User user, WorkspaceRole role) {
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build()));
    }

    private void task(Agency agency, PayrollPeriod period, User assignee, String status, String value) {
        taskRepository.save(Task.builder()
                .title("Pay task " + UUID.randomUUID()).workspaceId(agency.ws().getId()).status(status)
                .payrollPeriodId(period.getId())
                .assigneeId(assignee.getId()).assignedById(agency.admin().getId())
                .value(new BigDecimal(value)).wageVND(new BigDecimal(value))
                .editorCurrency("VND").editorAmount(new BigDecimal(value))
                .isArchived(false).version(0).build());
    }

    /**
     * In the OPEN period "October 2026" — editor A: 1,000,000 + 500,000 pending (Đang thực hiện, A2), 300,000 in Quá hạn,
     * 2,000,000 completed. Editor B: 9,000,000 pending, 5,000,000 + 1,000,000 in Quá hạn. Plus a task of editor A in an OLDER
     * open period, which the default period never counts.
     */
    private Agency newAgency() throws InterruptedException {
        Profile profile = profileRepository.save(Profile.builder().name("Q4bProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Q4b_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        PayrollPeriod older = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("September 2026").build());
        Thread.sleep(5); // "newest" = greatest createdAt (millisecond precision)
        PayrollPeriod october = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("October 2026").status(PayrollPeriodStatus.OPEN).build());
        User admin = newUser("q4b_admin");
        join(ws, admin, WorkspaceRole.ADMIN);
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        User editorA = newUser("q4b_editor_a");
        join(ws, editorA, WorkspaceRole.MEMBER);
        User editorB = newUser("q4b_editor_b");
        join(ws, editorB, WorkspaceRole.MEMBER);
        Agency agency = new Agency(ws, october, admin, editorA, editorB);

        task(agency, october, editorA, TaskStatusCatalog.IN_PROGRESS, "1000000");
        task(agency, october, editorA, TaskStatusCatalog.REVIEW_A2, "500000");
        task(agency, october, editorA, TaskStatusCatalog.OVERDUE, "300000");
        task(agency, october, editorA, TaskStatusCatalog.COMPLETED, "2000000");
        task(agency, october, editorB, TaskStatusCatalog.IN_PROGRESS, "9000000");
        task(agency, october, editorB, TaskStatusCatalog.OVERDUE, "5000000");
        task(agency, october, editorB, TaskStatusCatalog.OVERDUE, "1000000");
        task(agency, older, editorA, TaskStatusCatalog.IN_PROGRESS, "777000");
        return agency;
    }

    private JsonNode myPending(Workspace ws, User caller) throws Exception {
        String body = mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/payroll/me/pending")
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("data");
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()), expected + " vs " + node);
    }

    /** Q4b — the editor's own pending pay of the newest open period, without the Quá hạn task, which is counted apart. */
    @Test
    void anEditorReadsTheirOwnPendingPay_withTheOverdueTasksCountedApart_Q4b() throws Exception {
        Agency agency = newAgency();

        JsonNode mine = myPending(agency.ws(), agency.editorA());

        assertEquals(agency.editorA().getId(), mine.get("userId").asString());
        assertEquals(agency.ws().getId(), mine.get("workspaceId").asString());
        assertEquals(agency.period().getId(), mine.get("payrollPeriodId").asString());
        assertEquals("October 2026", mine.get("periodName").asString());
        assertEquals("VND", mine.get("payoutCurrency").asString());
        assertEquals(2, mine.get("pendingTaskCount").asLong());
        assertAmount("1500000", mine.get("pendingRevenue"));
        assertAmount("1500000", mine.get("pendingPayout"));
        assertEquals(1, mine.get("overdueExcludedCount").asLong());
        assertAmount("300000", mine.get("overdueExcludedRevenue"));
        assertAmount("300000", mine.get("overdueExcludedPayout"));
        assertEquals(1, mine.get("approvedTaskCount").asLong());
        assertAmount("2000000", mine.get("approvedRevenue"));

        JsonNode theirs = myPending(agency.ws(), agency.editorB());
        assertEquals(agency.editorB().getId(), theirs.get("userId").asString());
        assertEquals(2, theirs.get("overdueExcludedCount").asLong());
        assertAmount("6000000", theirs.get("overdueExcludedRevenue"));
        assertAmount("9000000", theirs.get("pendingRevenue"));
    }

    /**
     * Own-only: the editor's response never carries another member's figures, and the one screen that lists everyone (the
     * admin Salary page of the period) stays closed to them.
     */
    @Test
    void anEditorCannotReadAnotherMembersPay() throws Exception {
        Agency agency = newAgency();

        String body = mockMvc.perform(get("/api/v1/workspaces/" + agency.ws().getId() + "/payroll/me/pending")
                        .header("Authorization", bearerFor(agency.editorA())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertFalse(body.contains(agency.editorB().getId()), body);
        assertFalse(body.contains("9000000") || body.contains("6000000"), body);

        String denied = mockMvc.perform(get("/api/v1/workspaces/" + agency.ws().getId() + "/payroll/periods/"
                        + agency.period().getId())
                        .header("Authorization", bearerFor(agency.editorA())))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();
        assertTrue(denied.contains("\"code\":1103"), denied);
    }

    /** A stranger gets the generic 1103 — byte-identical for a real foreign workspace and a random id (IDOR). */
    @Test
    void aNonMemberGetsTheGenericDenial_sameAsARandomId() throws Exception {
        Agency agency = newAgency();
        User outsider = newUser("q4b_outsider");

        String foreign = mockMvc.perform(get("/api/v1/workspaces/" + agency.ws().getId() + "/payroll/me/pending")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();
        String random = mockMvc.perform(get("/api/v1/workspaces/" + UUID.randomUUID() + "/payroll/me/pending")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();

        assertTrue(foreign.contains("\"code\":1103"), foreign);
        assertEquals(foreign, random);
    }

    /** Q4b — the admin Salary rows of the period carry each editor's Quá hạn tasks, kept out of their pending figures. */
    @Test
    void theAdminPayrollRowsCarryTheOverdueExcludedFigures_Q4b() throws Exception {
        Agency agency = newAgency();

        String body = mockMvc.perform(get("/api/v1/workspaces/" + agency.ws().getId() + "/payroll/periods/"
                        + agency.period().getId())
                        .header("Authorization", bearerFor(agency.admin())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode editors = objectMapper.readTree(body).get("data").get("editors");

        int seen = 0;
        for (JsonNode row : editors) {
            String userId = row.get("userId").asString();
            if (userId.equals(agency.editorA().getId())) {
                assertEquals(1, row.get("overdueExcludedCount").asLong());
                assertAmount("300000", row.get("overdueExcludedRevenue"));
                assertAmount("1500000", row.get("pendingRevenue"));
                assertAmount("2000000", row.get("completedRevenue"));
                seen++;
            } else if (userId.equals(agency.editorB().getId())) {
                assertEquals(2, row.get("overdueExcludedCount").asLong());
                assertAmount("6000000", row.get("overdueExcludedRevenue"));
                assertAmount("9000000", row.get("pendingRevenue"));
                seen++;
            } else if (userId.equals(agency.admin().getId())) {
                assertEquals(0, row.get("overdueExcludedCount").asLong());
                assertAmount("0", row.get("overdueExcludedRevenue"));
                seen++;
            }
        }
        assertEquals(3, seen);
    }
}
