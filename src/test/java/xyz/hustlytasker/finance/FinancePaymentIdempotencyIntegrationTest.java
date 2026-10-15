package xyz.hustlytasker.finance;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * QA R3 VQ-03 (2026-10-09), real Postgres, through the HTTP route — one Record payment submission is ONE payment.
 *
 * <p>The client sends an operation key with each submission in the {@code Idempotency-Key} header (the same header the
 * review upload route already uses). The key is scoped to the workspace ({@code UNIQUE ("workspaceId", "idempotencyKey")
 * WHERE "idempotencyKey" IS NOT NULL}, V79):
 * <ul>
 *   <li>same key + same payload ⇒ the payment recorded the first time comes back: no second row, no second audit line, the
 *       invoice status is not recomputed;</li>
 *   <li>same key + another payload ⇒ 1600, nothing saved;</li>
 *   <li>concurrent submissions with one key ⇒ the unique index lets exactly one insert win; every other one is answered with
 *       the winner (all 200, one id, one row, one audit line);</li>
 *   <li>no key ⇒ as before (an old client keeps working, every submission is a payment); two DIFFERENT keys with the same
 *       amount/note are two real payments — nothing is ever de-duplicated by amount, note or date.</li>
 * </ul>
 * Written so it compiles against the code before the fix (header + JSON + JDBC counts only): run there it is red.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class FinancePaymentIdempotencyIntegrationTest {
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
    @Autowired private InvoiceService invoiceService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private BillingProfileRepository billingProfileRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private JdbcTemplate jdbc;

    private record Fixture(User admin, String workspaceId, String profileId, String billingProfileId, Integer clientId) {
    }

    private Fixture fixture(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Profile profile = profileRepository.save(Profile.builder().name("IDEM_" + tag + "_" + suffix).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("IDEMWS_" + tag + "_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("idem_" + tag + "_" + suffix)
                .email("idem_" + tag + "_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        BillingProfile bp = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("ABC").bankName("VCB").accountNumber("123").currency("USD")
                .profileId(profile.getId()).build());
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', 0, now()) RETURNING id",
                Integer.class, "IdemClient_" + suffix, profile.getId());
        return new Fixture(admin, ws.getId(), profile.getId(), bp.getId(), clientId);
    }

    /** A SENT invoice of {@code price} for the fixture's client. */
    private String invoice(Fixture f, String price) {
        String taskId = taskRepository.save(Task.builder().title("IDEM task " + UUID.randomUUID())
                .workspaceId(f.workspaceId()).clientId(f.clientId()).status(TaskStatusCatalog.COMPLETED)
                .jobPriceUSD(new BigDecimal(price)).invoiceStatus(InvoiceTaskStatus.UNBILLED)
                .isArchived(false).version(0).build()).getId();
        return invoiceService.createInvoiceRecord(f.admin().getId(), f.workspaceId(), CreateInvoiceRequest.builder()
                .clientId(f.clientId()).taskIds(List.of(taskId)).billingProfileId(f.billingProfileId())
                .requestedDepositDeduction(BigDecimal.ZERO).build()).getId();
    }

    private static String body(Fixture f, String invoiceId, String amount, String note) {
        return "{\"clientId\":" + f.clientId()
                + (invoiceId == null ? "" : ",\"invoiceId\":\"" + invoiceId + "\"")
                + ",\"amount\":" + amount + ",\"method\":\"Bank transfer\""
                + (note == null ? "" : ",\"note\":\"" + note + "\"") + "}";
    }

    private MockHttpServletResponse record(Fixture f, String key, String body) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/workspaces/" + f.workspaceId() + "/finance/payments")
                .with(csrf())
                .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(
                        f.admin().getId(), f.admin().getRole().name(), f.admin().getSessionVersion()))
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private static String paymentId(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.data.id");
    }

    private static int errorCode(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }

    private long paymentsOfClient(Fixture f) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Payment\" WHERE \"workspaceId\" = ? AND \"clientId\" = ?",
                Long.class, f.workspaceId(), f.clientId());
    }

    private long auditLines(String paymentId) {
        return jdbc.queryForObject("SELECT count(*) FROM \"AuditLog\" WHERE action = 'finance.payment_recorded' "
                + "AND \"targetId\" = ?", Long.class, paymentId);
    }

    private InvoiceStatus status(String invoiceId) {
        return invoiceRepository.findById(invoiceId).orElseThrow().getStatus();
    }

    @Test
    void theSameKeyTwiceRecordsOnePayment_secondCallReturnsTheFirst_noSecondAudit() throws Exception {
        Fixture f = fixture("seq");
        String invoiceId = invoice(f, "100");
        String key = "rec-" + UUID.randomUUID();

        MockHttpServletResponse first = record(f, key, body(f, invoiceId, "40", "first instalment"));
        MockHttpServletResponse retry = record(f, key, body(f, invoiceId, "40", "first instalment"));

        assertEquals(200, first.getStatus(), first.getContentAsString());
        assertEquals(200, retry.getStatus(), retry.getContentAsString());
        assertEquals(paymentId(first), paymentId(retry), "the retry answers with the payment recorded the first time");
        assertEquals(1L, paymentsOfClient(f), "one submission, one payment row");
        assertEquals(1L, auditLines(paymentId(first)), "one audit line");
        assertEquals(InvoiceStatus.SENT, status(invoiceId), "40 of 100 is still not paid");
    }

    @Test
    void aRetryAfterTheInvoiceBecamePaidStillReturnsTheSamePaymentAndChangesNothing() throws Exception {
        Fixture f = fixture("paid");
        String invoiceId = invoice(f, "100");
        String key = "rec-" + UUID.randomUUID();

        MockHttpServletResponse first = record(f, key, body(f, invoiceId, "100", null));
        assertEquals(InvoiceStatus.PAID, status(invoiceId));
        MockHttpServletResponse retry = record(f, key, body(f, invoiceId, "100.00", null));

        assertEquals(200, retry.getStatus(), retry.getContentAsString());
        assertEquals(paymentId(first), paymentId(retry));
        assertEquals(1L, paymentsOfClient(f));
        assertEquals(1L, auditLines(paymentId(first)));
        assertEquals(InvoiceStatus.PAID, status(invoiceId));
    }

    @Test
    void theSameKeyWithAnotherPayloadIsRefusedWith1600AndNothingIsSaved() throws Exception {
        Fixture f = fixture("diff");
        String invoiceId = invoice(f, "100");
        String key = "rec-" + UUID.randomUUID();
        MockHttpServletResponse first = record(f, key, body(f, invoiceId, "40", "a"));
        assertEquals(200, first.getStatus(), first.getContentAsString());

        for (String other : List.of(body(f, invoiceId, "41", "a"), body(f, invoiceId, "40", "b"),
                body(f, null, "40", "a"))) {
            MockHttpServletResponse refused = record(f, key, other);
            assertEquals(409, refused.getStatus(), refused.getContentAsString());
            assertEquals(1600, errorCode(refused), refused.getContentAsString());
        }
        assertEquals(1L, paymentsOfClient(f), "nothing saved for a reused key");
        assertEquals(InvoiceStatus.SENT, status(invoiceId));
    }

    @Test
    void concurrentSubmissionsWithOneKey_exactlyOneRow_everyCallerGetsTheWinner() throws Exception {
        Fixture f = fixture("race");
        String invoiceId = invoice(f, "100");
        String key = "rec-" + UUID.randomUUID();
        String body = body(f, invoiceId, "100", "paid in full");

        List<MockHttpServletResponse> responses = race(8, () -> record(f, key, body));

        Set<String> ids = new HashSet<>();
        for (MockHttpServletResponse response : responses) {
            assertEquals(200, response.getStatus(), response.getContentAsString());
            ids.add(paymentId(response));
        }
        assertEquals(1, ids.size(), "every caller is answered with the one winning payment: " + ids);
        assertEquals(1L, paymentsOfClient(f), "exactly one row");
        assertEquals(1L, auditLines(ids.iterator().next()), "exactly one audit line");
        assertEquals(InvoiceStatus.PAID, status(invoiceId));
    }

    @Test
    void concurrentSubmissionsWithOneKeyAndNoInvoice_exactlyOneRow() throws Exception {
        Fixture f = fixture("race_noinv");
        String key = "rec-" + UUID.randomUUID();
        String body = body(f, null, "25", "deposit");

        List<MockHttpServletResponse> responses = race(8, () -> record(f, key, body));

        Set<String> ids = new HashSet<>();
        for (MockHttpServletResponse response : responses) {
            assertEquals(200, response.getStatus(), response.getContentAsString());
            ids.add(paymentId(response));
        }
        assertEquals(1, ids.size(), "one winner: " + ids);
        assertEquals(1L, paymentsOfClient(f));
    }

    @Test
    void noKeyBehavesAsBefore_andTwoDifferentKeysAreTwoRealPayments() throws Exception {
        Fixture f = fixture("nokey");
        String invoiceId = invoice(f, "100");

        MockHttpServletResponse a = record(f, null, body(f, invoiceId, "10", "same"));
        MockHttpServletResponse b = record(f, null, body(f, invoiceId, "10", "same"));
        MockHttpServletResponse c = record(f, "rec-" + UUID.randomUUID(), body(f, invoiceId, "10", "same"));
        MockHttpServletResponse d = record(f, "rec-" + UUID.randomUUID(), body(f, invoiceId, "10", "same"));

        for (MockHttpServletResponse r : List.of(a, b, c, d)) {
            assertEquals(200, r.getStatus(), r.getContentAsString());
        }
        assertNotEquals(paymentId(c), paymentId(d));
        assertEquals(4L, paymentsOfClient(f), "never de-duplicated by amount, note or date");
    }

    @Test
    void theKeyIsScopedToTheWorkspace() throws Exception {
        Fixture one = fixture("scope1");
        Fixture two = fixture("scope2");
        String key = "rec-" + UUID.randomUUID();

        MockHttpServletResponse a = record(one, key, body(one, null, "10", null));
        MockHttpServletResponse b = record(two, key, body(two, null, "10", null));

        assertEquals(200, a.getStatus(), a.getContentAsString());
        assertEquals(200, b.getStatus(), b.getContentAsString());
        assertNotEquals(paymentId(a), paymentId(b));
        assertEquals(1L, paymentsOfClient(one));
        assertEquals(1L, paymentsOfClient(two));
    }

    private static List<MockHttpServletResponse> race(int callers, Callable<MockHttpServletResponse> call)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<MockHttpServletResponse> out = new ArrayList<>();
            for (Future<MockHttpServletResponse> future : futures) {
                out.add(future.get(60, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
