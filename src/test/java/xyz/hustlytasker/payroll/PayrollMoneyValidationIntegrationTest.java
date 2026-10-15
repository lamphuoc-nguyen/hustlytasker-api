package xyz.hustlytasker.payroll;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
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
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F13 Giai đoạn D — money validation of a payment, carried over to payroll periods (round A, Q1=B). The client no longer sends
 * base, bonus or total: the base is the snapshot's (an override needs a reason — 1607 — and is never negative), the bonus is
 * the Lock's {@code MonthlyBonus} (whatever a client puts in a {@code bonus} field is ignored, so it can never pick its own
 * bonus — what {@code PAYROLL_BONUS_MISMATCH} used to guard), and total = base + bonus exactly, scale differences included.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollMoneyValidationIntegrationTest {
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
    @Autowired private PayrollRepository payrollRepository;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;
    @Autowired private xyz.hustlytasker.tenant.repository.ProfileAccessRepository profileAccessRepository;
    @Autowired private ObjectMapper objectMapper;

    private record Fixture(String workspaceId, String profileId, String periodId, String adminBearer, String editorId) {
    }

    /** A LOCKED period whose snapshot owes the editor {@code base} dong. */
    private Fixture newFixture(String base) {
        Profile profile = profileRepository.save(Profile.builder().name("F13MoneyProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F13Money_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder()
                .username("f13_money_admin_" + UUID.randomUUID()).email("f13money_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        profileAccessRepository.save(xyz.hustlytasker.tenant.entity.ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(xyz.hustlytasker.tenant.entity.ProfileRole.ADMIN).build());
        User editor = userRepository.save(User.builder()
                .username("f13_money_editor_" + UUID.randomUUID()).email("f13moneyeditor_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build()));
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId())
                .profileId(profile.getId()).name("August 2026").status(PayrollPeriodStatus.LOCKED)
                .lockedAt(LocalDateTime.now()).build());
        payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId()).workspaceId(ws.getId())
                .kind(PayrollPeriodItemKind.TASK).taskId(UUID.randomUUID().toString()).assigneeId(editor.getId())
                .valueVnd(new BigDecimal(base)).build());
        String bearer = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        return new Fixture(ws.getId(), profile.getId(), period.getId(), bearer, editor.getId());
    }

    private void givenCalculatedBonus(Fixture f, BigDecimal amount) {
        monthlyBonusRepository.save(MonthlyBonus.builder()
                .userId(f.editorId()).payrollPeriodId(f.periodId())
                .workspaceId(f.workspaceId()).profileId(f.profileId())
                .rank(1).revenue(BigDecimal.valueOf(100)).bonusAmount(amount)
                .bonusPercent(BigDecimal.TEN).executionTimeHours(0d)
                .calculatedAt(LocalDateTime.now()).build());
    }

    private MvcResult pay(Fixture f, String json) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + f.workspaceId() + "/payroll/periods/" + f.periodId() + "/payments")
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(json))
                .andReturn();
    }

    private boolean noPayment(Fixture f) {
        return payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(f.periodId(), f.editorId(), Payroll.STATUS_PAID)
                .isEmpty();
    }

    private static void assertStatusAndCode(MvcResult result, int status, int code) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertEquals(status, result.getResponse().getStatus(), content);
        assertTrue(content.contains("\"code\":" + code), content);
    }

    @Test
    void negativeBaseOverride_rejectedByBeanValidation() throws Exception {
        Fixture f = newFixture("100");
        assertStatusAndCode(pay(f, "{\"userId\":\"" + f.editorId() + "\",\"baseOverride\":-100,\"overrideReason\":\"x\"}"),
                400, 400);
        assertTrue(noPayment(f));
    }

    @Test
    void missingUserId_rejectedByBeanValidation() throws Exception {
        Fixture f = newFixture("100");
        assertStatusAndCode(pay(f, "{\"baseOverride\":100}"), 400, 400);
        assertTrue(noPayment(f));
    }

    // Q1=B — another base than the server's needs a reason (the cross-field rule no annotation can express).
    @Test
    void overrideDifferentFromTheComputedBaseWithoutAReason_isPayrollBaseOverrideNeedsReason() throws Exception {
        Fixture f = newFixture("100");
        assertStatusAndCode(pay(f, "{\"userId\":\"" + f.editorId() + "\",\"baseOverride\":120}"), 400, 1607);
        assertTrue(noPayment(f));
    }

    // The bonus is not the client's to choose: a bonus field in the body is ignored, the Lock's MonthlyBonus is paid.
    @Test
    void aBonusSentByTheClientIsIgnored_theCalculatedBonusIsPaid() throws Exception {
        Fixture f = newFixture("100");
        givenCalculatedBonus(f, BigDecimal.valueOf(20));
        MvcResult result = pay(f, "{\"userId\":\"" + f.editorId() + "\",\"bonus\":50,\"totalAmount\":150}");
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        JsonNode paid = objectMapper.readTree(result.getResponse().getContentAsString()).get("data");
        assertEquals(0, new BigDecimal("20").compareTo(paid.get("bonus").decimalValue()));
        assertEquals(0, new BigDecimal("120").compareTo(paid.get("totalAmount").decimalValue()));
    }

    // Boundary — a snapshot worth exactly zero is a payment of zero (total 0 = 0 + 0).
    @Test
    void allZero_succeeds() throws Exception {
        Fixture f = newFixture("0");
        MvcResult result = pay(f, "{\"userId\":\"" + f.editorId() + "\"}");
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        assertTrue(!noPayment(f));
    }

    // Boundary — fractional amounts add up exactly (scale differences, "120.00" vs "120", never make a sum look wrong).
    @Test
    void fractionalAmountsSummingExactly_succeeds() throws Exception {
        Fixture f = newFixture("100.25");
        givenCalculatedBonus(f, new BigDecimal("19.75"));
        MvcResult result = pay(f, "{\"userId\":\"" + f.editorId() + "\"}");
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        Payroll row = payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(f.periodId(), f.editorId(),
                Payroll.STATUS_PAID).orElseThrow();
        assertEquals(0, new BigDecimal("120.00").compareTo(row.getTotalAmount()));
        // The same figures again is a retry, not a different payment.
        assertEquals(200, pay(f, "{\"userId\":\"" + f.editorId() + "\",\"baseOverride\":100.250}").getResponse().getStatus());
    }
}
