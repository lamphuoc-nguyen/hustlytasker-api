package xyz.hustlytasker.payroll;

import tools.jackson.databind.ObjectMapper;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VQ-04 (QA R1, 2026-10-03) — a PAID payroll row is immutable through Record payment. Before the fix confirm upserted: a
 * second confirm rewrote a paid 500,000 into any other figure without a revert. Payroll period round A moved the route to
 * {@code POST …/payroll/periods/{periodId}/payments} and the base to the server (Q1=B: the admin can only override it with a
 * reason); the VQ-04 intent is unchanged:
 * <ul>
 *   <li>different figures on a PAID row are refused with {@code PAYROLL_ALREADY_PAID} (1594) and the row is unchanged;</li>
 *   <li>the identical request again is a retry: 200 with the stored row, no write, no second audit row;</li>
 *   <li>a correction is Revert (audited — the row now stays as REVERTED, Q5=A) then Record, which records the new figures;</li>
 *   <li>simultaneous payments for one editor are serialised by the period's advisory lock: one PAID row, no 500.</li>
 * </ul>
 * Every payment is in dong, so no FX rate is fetched.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollPaidImmutabilityIntegrationTest {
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
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private PayrollRepository payrollRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    private record Fixture(String workspaceId, String periodId, String adminBearer, String editorId) {
    }

    /** A LOCKED period whose snapshot owes the editor 500,000 (nobody in the bonus tiers). */
    private Fixture newFixture() {
        Profile profile = profileRepository.save(Profile.builder().name("VQ04Profile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("VQ04_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder()
                .username("vq04_admin_" + UUID.randomUUID()).email("vq04admin_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        User editor = userRepository.save(User.builder()
                .username("vq04_editor_" + UUID.randomUUID()).email("vq04editor_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build()));
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("October 2026").status(PayrollPeriodStatus.LOCKED)
                .lockedAt(LocalDateTime.now()).lockedById(admin.getId()).build());
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId()).workspaceId(ws.getId())
                .kind(PayrollPeriodItemKind.TASK).taskId(UUID.randomUUID().toString()).assigneeId(editor.getId())
                .valueVnd(new BigDecimal("500000")).build());
        String bearer = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        return new Fixture(ws.getId(), period.getId(), bearer, editor.getId());
    }

    /** {@code base} null = the computed 500,000; anything else is an override with a reason. */
    private String body(Fixture f, Long base) {
        Map<String, Object> body = new HashMap<>();
        body.put("userId", f.editorId());
        if (base != null) {
            body.put("baseOverride", base);
            body.put("overrideReason", "corrected by the admin");
        }
        return objectMapper.writeValueAsString(body);
    }

    private String paymentsUrl(Fixture f) {
        return "/api/v1/workspaces/" + f.workspaceId() + "/payroll/periods/" + f.periodId() + "/payments";
    }

    private MvcResult confirm(Fixture f, Long base) throws Exception {
        return mockMvc.perform(post(paymentsUrl(f))
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(body(f, base)))
                .andReturn();
    }

    private Payroll paidRow(Fixture f) {
        return payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(f.periodId(), f.editorId(), Payroll.STATUS_PAID)
                .orElseThrow(() -> new AssertionError("no PAID Payroll row for the editor"));
    }

    private int payrollRows(Fixture f, String status) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM \"Payroll\" WHERE \"userId\" = ? AND \"payrollPeriodId\" = ? AND status = ?",
                Integer.class, f.editorId(), f.periodId(), status);
        return n == null ? 0 : n;
    }

    private int auditRows(Fixture f, String action) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM \"AuditLog\" WHERE \"workspaceId\" = ? AND action = ?",
                Integer.class, f.workspaceId(), action);
        return n == null ? 0 : n;
    }

    private static void assertCode(MvcResult result, int code) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertTrue(content.contains("\"code\":" + code), "expected error code " + code + ", got " + content);
    }

    @Test
    void confirmAgainWithOtherFigures_refusedWithAlreadyPaid_rowUnchanged() throws Exception {
        Fixture f = newFixture();
        assertEquals(200, confirm(f, null).getResponse().getStatus());
        Payroll before = paidRow(f);

        MvcResult second = confirm(f, 999_999_999L);

        assertEquals(400, second.getResponse().getStatus());
        assertCode(second, 1594);
        Payroll after = paidRow(f);
        assertEquals(before.getId(), after.getId());
        assertEquals(0, new BigDecimal("500000").compareTo(after.getBaseSalary()));
        assertEquals(0, new BigDecimal("500000").compareTo(after.getTotalAmount()));
        assertEquals(0, new BigDecimal("500000").compareTo(after.getPayoutAmount()));
        assertEquals(before.getPaidAt(), after.getPaidAt());
        assertEquals(1, payrollRows(f, Payroll.STATUS_PAID));
        assertEquals(1, auditRows(f, "payroll.payment_confirmed"));
    }

    @Test
    void identicalRetry_returnsTheStoredRow_noWriteNoSecondAudit() throws Exception {
        Fixture f = newFixture();
        MvcResult first = confirm(f, null);
        assertEquals(200, first.getResponse().getStatus());
        Payroll before = paidRow(f);

        MvcResult retry = confirm(f, null);

        assertEquals(200, retry.getResponse().getStatus());
        assertTrue(retry.getResponse().getContentAsString().contains("\"id\":\"" + before.getId() + "\""),
                "the retry must answer with the stored row: " + retry.getResponse().getContentAsString());
        Payroll after = paidRow(f);
        assertEquals(before.getId(), after.getId());
        assertEquals(before.getPaidAt(), after.getPaidAt());
        assertEquals(1, payrollRows(f, Payroll.STATUS_PAID));
        assertEquals(1, auditRows(f, "payroll.payment_confirmed"));
    }

    @Test
    void revertThenConfirm_recordsTheNewFigures() throws Exception {
        Fixture f = newFixture();
        assertEquals(200, confirm(f, null).getResponse().getStatus());

        mockMvc.perform(delete(paymentsUrl(f) + "/" + f.editorId())
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content("{\"reason\":\"wrong base\"}"))
                .andExpect(status().isOk());
        assertEquals(0, payrollRows(f, Payroll.STATUS_PAID));
        assertEquals(1, payrollRows(f, Payroll.STATUS_REVERTED), "Q5=A: the reverted payment stays");

        MvcResult corrected = confirm(f, 650_000L);

        assertEquals(200, corrected.getResponse().getStatus());
        Payroll after = paidRow(f);
        assertEquals(0, new BigDecimal("650000").compareTo(after.getBaseSalary()));
        assertEquals(0, new BigDecimal("650000").compareTo(after.getTotalAmount()));
        assertEquals(0, new BigDecimal("500000").compareTo(after.getComputedBase()));
        assertEquals(1, payrollRows(f, Payroll.STATUS_PAID));
        assertEquals(1, payrollRows(f, Payroll.STATUS_REVERTED));
        assertEquals(1, auditRows(f, "payroll.payment_reverted"));
        assertEquals(2, auditRows(f, "payroll.payment_confirmed"));
    }

    // Two admins (or two tabs) recording different figures at once: the period advisory lock lets one in; the other then sees
    // the PAID row and is refused. One row, the winner's figures, no 500 (no unique-key violation).
    @Test
    void twoConcurrentConfirmsWithDifferentFigures_onePaidRow_noServerError() throws Exception {
        Fixture f = newFixture();
        List<Long> bases = new ArrayList<>();
        bases.add(null);
        bases.add(600_000L);
        List<MvcResult> results = race(f, bases);

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
        assertEquals(1, statuses.stream().filter(s -> s == 200).count(), "exactly one payment wins: " + statuses);
        assertEquals(1, statuses.stream().filter(s -> s == 400).count(), "the other is refused, not a 500: " + statuses);
        int winner = statuses.indexOf(200);
        assertCode(results.get(1 - winner), 1594);
        assertEquals(1, payrollRows(f, Payroll.STATUS_PAID));
        BigDecimal expected = bases.get(winner) == null ? new BigDecimal("500000") : BigDecimal.valueOf(bases.get(winner));
        assertEquals(0, expected.compareTo(paidRow(f).getBaseSalary()));
        assertEquals(1, auditRows(f, "payroll.payment_confirmed"));
    }

    // The same payment sent four times at once (double clicks, a replayed bulk run): all succeed, one row, one audit row.
    @Test
    void concurrentIdenticalConfirms_allSucceed_oneRowOneAudit() throws Exception {
        Fixture f = newFixture();
        List<Long> bases = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            bases.add(null);
        }
        List<MvcResult> results = race(f, bases);

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
        assertTrue(statuses.stream().allMatch(s -> s == 200), "every identical payment answers 200: " + statuses);
        assertEquals(1, payrollRows(f, Payroll.STATUS_PAID));
        assertEquals(0, new BigDecimal("500000").compareTo(paidRow(f).getBaseSalary()));
        assertEquals(1, auditRows(f, "payroll.payment_confirmed"));
    }

    private List<MvcResult> race(Fixture f, List<Long> bases) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(bases.size());
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Long base : bases) {
                futures.add(pool.submit(() -> {
                    startingGate.await();
                    return confirm(f, base);
                }));
            }
            startingGate.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdown();
        }
    }
}
