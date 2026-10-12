package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskProfitCalculator;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * QA R3 VQ-05 (2026-10-09), real Postgres, through the HTTP routes — a task has ONE wage figure.
 *
 * <p>Payroll counts {@code Task.value} ({@code sumValueByAssigneeIdForStatuses}), profit and the task list read
 * {@code wageVND} ({@code TaskProfitCalculator}, {@code TaskListItemResponse}), and the agreed pay ({@code editorAmount},
 * VND) follows {@code wageVND}. So after every write — PATCH, bulk update, create, batch create (MCP goes through the same
 * services, see {@code McpWriteToolsIntegrationTest}) — {@code value == wageVND}: one of them sent sets both; both sent and
 * different is refused with 1601 and nothing is written.
 *
 * <p>Written so it compiles against the code before the fix (codes compared as numbers): run there it is red.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskWageSingleFigureIntegrationTest {

    private static final int TASK_WAGE_MISMATCH = 1601;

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
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;

    record Fixture(Workspace ws, User admin) {
    }

    private Fixture fixture(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + suffix).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username(tag + "_admin_" + suffix)
                .email(tag + "_admin_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0)
                .emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId())
                .role(WorkspaceRole.ADMIN).build());
        return new Fixture(ws, admin);
    }

    /** value = wageVND = editorAmount = 100 000, price $10 at 25 300, profit 153 000 (as the app would have written it). */
    private Task newTask(Fixture f) {
        return taskRepository.save(Task.builder().title("W_" + UUID.randomUUID()).workspaceId(f.ws().getId())
                .profileId(f.ws().getProfileId()).status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .value(new BigDecimal("100000")).wageVND(new BigDecimal("100000"))
                .editorCurrency("VND").editorAmount(new BigDecimal("100000"))
                .jobPriceUSD(new BigDecimal("10")).exchangeRate(new BigDecimal("25300"))
                .profitVND(new BigDecimal("153000"))
                .isArchived(false).isPenalized(false).version(0).build());
    }

    private Task reload(String id) {
        return taskRepository.findById(id).orElseThrow();
    }

    private static void assertMoney(String expected, BigDecimal actual, String what) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), what + " (was " + actual + ")");
    }

    /** value, wageVND and editorAmount are the one figure; profit is computed from it. */
    private static void assertOneWage(Task t, String wage) {
        assertMoney(wage, t.getValue(), "value (payroll)");
        assertMoney(wage, t.getWageVND(), "wageVND (profit, list)");
        assertMoney(wage, t.getEditorAmount(), "editorAmount (agreed pay, VND)");
        assertEquals("VND", t.getEditorCurrency());
        assertMoney(TaskProfitCalculator.calculate(t.getJobPriceUSD(), t.getExchangeRate(), new BigDecimal(wage), null)
                .toPlainString(), t.getProfitVND(), "profit from the same wage");
    }

    private MockHttpServletResponse send(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req,
                                         User caller, Object body) throws Exception {
        return mockMvc.perform(req.with(csrf())
                        .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(
                                caller.getId(), caller.getRole().name(), caller.getSessionVersion()))
                        .contentType("application/json").content(objectMapper.writeValueAsString(body)))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse patchTask(Fixture f, Task t, Map<String, Object> body) throws Exception {
        return send(patch("/api/v1/tasks/" + t.getId()), f.admin(), body);
    }

    private static int code(MockHttpServletResponse r) throws Exception {
        return JsonPath.read(r.getContentAsString(), "$.code");
    }

    @Test
    void patchWithValueOnly_setsWageVndToo() throws Exception {
        Fixture f = fixture("w_value");
        Task t = newTask(f);

        MockHttpServletResponse r = patchTask(f, t, Map.of("value", 200000, "version", 0));

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertOneWage(reload(t.getId()), "200000");
    }

    @Test
    void patchWithWageVndOnly_setsValueToo() throws Exception {
        Fixture f = fixture("w_wage");
        Task t = newTask(f);

        MockHttpServletResponse r = patchTask(f, t, Map.of("wageVND", 150000, "version", 0));

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertOneWage(reload(t.getId()), "150000");
    }

    @Test
    void patchWithBothDifferent_isRefusedWith1601_nothingWritten() throws Exception {
        Fixture f = fixture("w_both");
        Task t = newTask(f);

        MockHttpServletResponse r = patchTask(f, t, Map.of("value", 200000, "wageVND", 150000, "version", 0));

        assertEquals(400, r.getStatus(), r.getContentAsString());
        assertEquals(TASK_WAGE_MISMATCH, code(r));
        Task after = reload(t.getId());
        assertEquals(0, after.getVersion(), "nothing written");
        assertOneWage(after, "100000");

        // The same figure twice (as a full form sends it) is fine, whatever its scale.
        MockHttpServletResponse same = patchTask(f, t, Map.of("value", 120000, "wageVND", new BigDecimal("120000.00"),
                "version", 0));
        assertEquals(200, same.getStatus(), same.getContentAsString());
        assertOneWage(reload(t.getId()), "120000");
    }

    @Test
    void bulkUpdateWithOneFigure_setsBoth_andBothDifferentRefusesTheWholeRequest() throws Exception {
        Fixture f = fixture("w_bulk");
        Task a = newTask(f);
        Task b = newTask(f);
        String url = "/api/v1/workspaces/" + f.ws().getId() + "/tasks/bulk/update";

        MockHttpServletResponse refused = send(post(url), f.admin(), Map.of("value", 1, "wageVND", 2,
                "items", List.of(Map.of("taskId", a.getId(), "version", 0), Map.of("taskId", b.getId(), "version", 0))));
        assertEquals(400, refused.getStatus(), refused.getContentAsString());
        assertEquals(TASK_WAGE_MISMATCH, code(refused));
        assertEquals(0, reload(a.getId()).getVersion());
        assertEquals(0, reload(b.getId()).getVersion());

        MockHttpServletResponse ok = send(post(url), f.admin(), Map.of("wageVND", 300000,
                "items", List.of(Map.of("taskId", a.getId(), "version", 0), Map.of("taskId", b.getId(), "version", 0))));
        assertEquals(200, ok.getStatus(), ok.getContentAsString());
        assertEquals(2, (int) JsonPath.read(ok.getContentAsString(), "$.data.succeeded"));
        assertOneWage(reload(a.getId()), "300000");
        assertOneWage(reload(b.getId()), "300000");

        MockHttpServletResponse valueOnly = send(post(url), f.admin(), Map.of("value", 50000,
                "items", List.of(Map.of("taskId", a.getId(), "version", 1))));
        assertEquals(200, valueOnly.getStatus(), valueOnly.getContentAsString());
        assertOneWage(reload(a.getId()), "50000");
    }

    @Test
    void createWithValueOnly_setsWageVnd_andBothDifferentIsRefused() throws Exception {
        Fixture f = fixture("w_create");
        String url = "/api/v1/workspaces/" + f.ws().getId() + "/tasks";

        MockHttpServletResponse created = send(post(url), f.admin(), Map.of("title", "Value only", "value", 80000,
                "jobPriceUSD", 10, "exchangeRate", 25300));
        assertEquals(200, created.getStatus(), created.getContentAsString());
        assertOneWage(reload(JsonPath.read(created.getContentAsString(), "$.data.id")), "80000");

        MockHttpServletResponse refused = send(post(url), f.admin(), Map.of("title", "Both differ", "value", 80000,
                "wageVND", 90000));
        assertEquals(400, refused.getStatus(), refused.getContentAsString());
        assertEquals(TASK_WAGE_MISMATCH, code(refused));
        assertEquals(1, taskRepository.findByWorkspaceId(f.ws().getId()).size(), "nothing created");
    }

    @Test
    void batchCreateRowWithBothDifferent_isRefused_orSkippedWhenAsked() throws Exception {
        Fixture f = fixture("w_batch");
        String url = "/api/v1/workspaces/" + f.ws().getId() + "/tasks/batch";
        Map<String, Object> bad = Map.of("title", "Bad row", "value", 1000, "wageVND", 2000);
        Map<String, Object> good = Map.of("title", "Good row", "value", 70000);

        MockHttpServletResponse refused = send(post(url), f.admin(), Map.of("rows", List.of(good, bad)));
        assertEquals(400, refused.getStatus(), refused.getContentAsString());
        assertEquals(TASK_WAGE_MISMATCH, code(refused));
        assertEquals(0, taskRepository.findByWorkspaceId(f.ws().getId()).size(), "all or nothing");

        MockHttpServletResponse skipped = send(post(url), f.admin(), Map.of("rows", List.of(good, bad),
                "skipInvalid", true));
        assertEquals(200, skipped.getStatus(), skipped.getContentAsString());
        assertEquals(1, (int) JsonPath.read(skipped.getContentAsString(), "$.data.count"));
        assertEquals(1, (int) JsonPath.read(skipped.getContentAsString(), "$.data.skipped.length()"));
        List<Task> tasks = taskRepository.findByWorkspaceId(f.ws().getId());
        assertEquals(1, tasks.size());
        assertOneWage(tasks.get(0), "70000");
    }
}
