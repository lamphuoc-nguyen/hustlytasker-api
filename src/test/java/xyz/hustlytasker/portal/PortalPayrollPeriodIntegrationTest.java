package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Payroll period round B (KE-HOACH-KY-LUONG §2.5, §10.3: the client sees period names) — the portal snapshot over HTTP.
 *
 * <ul>
 *   <li>{@code periods} = the payroll periods of the tasks and invoices this link shows, (id, name, workspaceId) — never a
 *       period of another client's work, another workspace or another agency, even when a row points at one;</li>
 *   <li>{@code workspaces} = the new-request wizard's picker (what {@code periods} was before round B); a payroll period id
 *       is not a workspace id for {@code submitClientRequest} (1180);</li>
 *   <li>tasks carry {@code payrollPeriodId}; invoices carry {@code payrollPeriodId} + {@code payrollPeriodName}.</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalPayrollPeriodIntegrationTest {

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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;

    private static final String BASE = "/api/v1/portal/share/";

    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "198.51." + (100 + n / 250) + "." + (1 + n % 250);
    }

    @Test
    void thePeriodsAreThoseOfTheLinksOwnTasksAndInvoices_neverAnotherClientsWorkspacesOrAgencys() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspace(agency, WorkspaceStatus.ACTIVE);
        Workspace closedDown = workspace(agency, WorkspaceStatus.SOFT_DELETED);
        Integer mine = newClient(agency.getId());
        Integer other = newClient(agency.getId());

        String october = period(ws, "October 2026");
        String september = period(ws, "September 2026");
        String forOtherClient = period(ws, "Oct 2026 (Other client)");
        period(ws, "Unused period");
        String ofSoftDeletedWorkspace = period(closedDown, "Old workspace period");
        String ofSisterWorkspace = period(workspace(agency, WorkspaceStatus.ACTIVE), "Sister workspace period");
        Profile otherAgency = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        String ofOtherAgency = period(workspace(otherAgency, WorkspaceStatus.ACTIVE), "Their October");

        Task myTask = newTask(ws, mine, october);
        newTask(ws, other, forOtherClient);
        // Rows pointing at a period outside the link's workspaces (data changed by hand): the period must not surface.
        newTask(ws, mine, ofOtherAgency);
        newTask(ws, mine, ofSoftDeletedWorkspace);
        // ...or of another ACTIVE workspace of the same agency (covered by the link): a period counts only in its own one.
        newTask(ws, mine, ofSisterWorkspace);
        String myInvoice = invoice(ws, agency, mine, september);
        String poisonedInvoice = invoice(ws, agency, mine, ofOtherAgency);

        JsonNode data = snapshot(newLink(mine, agency.getId()));

        JsonNode periods = data.path("periods");
        assertEquals(List.of(october, september), ids(periods),
                "only the periods of this client's tasks and invoices, newest first; no other client's, no foreign one");
        assertEquals("October 2026", periods.get(0).path("name").asString());
        assertEquals(ws.getId(), periods.get(0).path("workspaceId").asString());
        assertTrue(periods.get(0).path("status").isMissingNode(), "a period's status is internal: not sent");

        assertTrue(ids(data.path("workspaces")).contains(ws.getId()), "the wizard picker: covered ACTIVE workspaces");
        assertTrue(!ids(data.path("workspaces")).contains(closedDown.getId()), "a soft-deleted workspace is not offered");

        JsonNode task = byId(data.path("tasks"), myTask.getId());
        assertEquals(october, task.path("payrollPeriodId").asString());

        JsonNode invoice = byId(data.path("invoices"), myInvoice);
        assertEquals(september, invoice.path("payrollPeriodId").asString());
        assertEquals("September 2026", invoice.path("payrollPeriodName").asString());
        JsonNode poisoned = byId(data.path("invoices"), poisonedInvoice);
        assertTrue(poisoned.path("payrollPeriodName").isNull(),
                "a period of another agency never resolves to a name, even if the column points at it");

        String body = objectMapper.writeValueAsString(data);
        for (String hidden : List.of("Oct 2026 (Other client)", "Unused period", "Old workspace period", "Their October",
                "Sister workspace period")) {
            assertTrue(!body.contains(hidden), "the snapshot must not carry '" + hidden + "'");
        }
    }

    @Test
    void aLinkWithNoTaskOrInvoiceHasNoPeriods_butKeepsTheWorkspacePicker() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspace(agency, WorkspaceStatus.ACTIVE);
        period(ws, "October 2026");
        Integer client = newClient(agency.getId());

        JsonNode data = snapshot(newLink(client, agency.getId()));

        assertEquals(0, data.path("periods").size());
        assertEquals(List.of(ws.getId()), ids(data.path("workspaces")));
    }

    @Test
    void aRequestIsFiledUnderAWorkspaceOfThePicker_aPayrollPeriodIdIsRefused() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspace(agency, WorkspaceStatus.ACTIVE);
        String october = period(ws, "October 2026");
        Integer client = newClient(agency.getId());
        String token = newLink(client, agency.getId());

        mockMvc.perform(post(BASE + token + "/requests").header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceId\":\"" + october + "\",\"title\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1180));
        mockMvc.perform(post(BASE + token + "/requests").header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceId\":\"" + ws.getId() + "\",\"title\":\"x\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true));
    }

    // ---- fixture -------------------------------------------------------------------------------------------------------

    private Workspace workspace(Profile profile, WorkspaceStatus status) {
        return workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(status).marketplaceOpen(true).build());
    }

    private Integer newClient(String profileId) {
        return jdbc.queryForObject("INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id", Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private String newLink(Integer clientId, String profileId) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder().tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId).createdAt(LocalDateTime.now()).build());
        return raw;
    }

    /** An OPEN period; "September …" is made 30 days older than the others, so "newest first" does not hang on timing. */
    private String period(Workspace ws, String name) {
        String id = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO \"PayrollPeriod\" (id, \"workspaceId\", \"profileId\", name, status, \"createdAt\", \"updatedAt\") "
                + "VALUES (?, ?, ?, ?, 'OPEN', ?, ?)", id, ws.getId(), ws.getProfileId(), name, now.minusDays(nameAge(name)), now);
        return id;
    }

    private static long nameAge(String name) {
        return name.startsWith("September") ? 30 : 0;
    }

    private Task newTask(Workspace ws, Integer clientId, String periodId) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).status(TaskStatusCatalog.REVIEW_A5)
                .isArchived(false).workspaceId(ws.getId()).clientId(clientId).payrollPeriodId(periodId).build());
    }

    private String invoice(Workspace ws, Profile agency, Integer clientId, String periodId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", \"subtotalAmount\", \"totalDue\", "
                        + "status, \"billingSnapshot\", \"workspaceId\", \"profileId\", \"payrollPeriodId\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, 'admin', 45, 45, 'SENT', '{\"currency\":\"USD\"}'::jsonb, ?, ?, ?, now())",
                id, "INV-PORTAL-" + id.substring(0, 8), clientId, ws.getId(), agency.getId(), periodId);
        return id;
    }

    private JsonNode snapshot(String token) throws Exception {
        MvcResult result = mockMvc.perform(get(BASE + token).header("X-Forwarded-For", isolatedIp())).andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(200, result.getResponse().getStatus(), body);
        return objectMapper.readTree(body).path("data");
    }

    private static List<String> ids(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : array) {
            out.add(n.path("id").asString());
        }
        return out;
    }

    private static JsonNode byId(JsonNode array, String id) {
        for (JsonNode n : array) {
            if (id.equals(n.path("id").asString())) {
                return n;
            }
        }
        throw new AssertionError(id + " not in " + ids(array));
    }
}
