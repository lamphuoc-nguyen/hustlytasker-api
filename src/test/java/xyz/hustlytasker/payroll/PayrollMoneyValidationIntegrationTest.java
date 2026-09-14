package xyz.hustlytasker.payroll;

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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F13 Giai đoạn D — msg#37 (D4) money validation: bean-level {@code @DecimalMin("0")} catches negative amounts
 * before the service even runs, the service's cross-field check ({@code totalAmount == baseSalary + bonus}) is
 * the constraint no annotation can express, and (since 2026-09-14) the bonus must equal the cycle's calculated
 * {@code MonthlyBonus}. Boundary at exactly zero must succeed — {@code @DecimalMin("0")} is inclusive and
 * 0 == 0+0. Every fixture cycle is locked, the only state a payment can be recorded in.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollMoneyValidationIntegrationTest {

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
    @Autowired private PayrollLockRepository payrollLockRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;
    @Autowired private xyz.hustlytasker.tenant.repository.ProfileAccessRepository profileAccessRepository;
    @Autowired private ObjectMapper objectMapper;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private record Fixture(String workspaceId, String profileId, String adminBearer, String editorId) {
    }

    private Fixture newFixture() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F13MoneyProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 F13Money_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());
        User admin = userRepository.save(User.builder()
                .username("f13_money_admin_" + UUID.randomUUID()).email("f13money@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        User editor = userRepository.save(User.builder()
                .username("f13_money_editor_" + UUID.randomUUID()).email("f13moneyeditor@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        // AF B5 (OPEN_ITEMS N46): confirm nay đòi (a) Profile ADMIN và (3) người nhận là thành viên workspace. Fixture cũ chỉ cấp
        // Workspace ADMIN và trả lương cho một user ngoài workspace — cả hai là thứ luật cũ cho qua. Luật mới ghim ở
        // ProfileLevelWriteRoleIntegrationTest; lớp này vẫn chỉ đo kiểm tiền.
        profileAccessRepository.save(xyz.hustlytasker.tenant.entity.ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(xyz.hustlytasker.tenant.entity.ProfileRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        payrollLockRepository.save(PayrollLock.builder()
                .month(8).year(2026).workspaceId(ws.getId()).profileId(profile.getId())
                .isLocked(true).lockedBy(admin.getId()).lockedAt(LocalDateTime.now()).build());
        return new Fixture(ws.getId(), profile.getId(), bearerFor(admin), editor.getId());
    }

    private void givenCalculatedBonus(Fixture f, BigDecimal amount) {
        monthlyBonusRepository.save(MonthlyBonus.builder()
                .userId(f.editorId()).month(8).year(2026)
                .workspaceId(f.workspaceId()).profileId(f.profileId())
                .rank(1).revenue(BigDecimal.valueOf(100)).bonusAmount(amount)
                .bonusPercent(BigDecimal.TEN).executionTimeHours(0d)
                .calculatedAt(LocalDateTime.now()).build());
    }

    private String body(Fixture f, Object base, Object bonus, Object total) {
        return objectMapper.writeValueAsString(Map.of(
                "userId", f.editorId(), "baseSalary", base, "bonus", bonus, "totalAmount", total));
    }

    @Test
    void confirmPayment_negativeBaseSalary_rejectedByBeanValidation() throws Exception {
        Fixture f = newFixture();
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspaceId() + "/payroll/payments")
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(body(f, -100, 0, -100)))
                .andExpect(status().isBadRequest());
        assertTrue(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(f.editorId(), 8, 2026, f.workspaceId()).isEmpty());
    }

    @Test
    void confirmPayment_negativeBonus_rejectedByBeanValidation() throws Exception {
        Fixture f = newFixture();
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspaceId() + "/payroll/payments")
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(body(f, 100, -50, 50)))
                .andExpect(status().isBadRequest());
    }

    // msg#37 (D4) — the cross-field check bean validation cannot express.
    @Test
    void confirmPayment_totalDoesNotEqualBasePlusBonus_throwsPayrollAmountInvalid() throws Exception {
        Fixture f = newFixture();
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspaceId() + "/payroll/payments")
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(body(f, 100, 20, 999)))
                .andExpect(status().isBadRequest())
                .andExpect(content -> assertTrue(content.getResponse().getContentAsString().contains("\"code\":1200")));
        assertTrue(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(f.editorId(), 8, 2026, f.workspaceId()).isEmpty());
    }

    // The bonus must equal this cycle's calculated MonthlyBonus — a consistent but bigger bonus is still refused.
    @Test
    void confirmPayment_bonusDiffersFromCalculatedBonus_throwsPayrollBonusMismatch() throws Exception {
        Fixture f = newFixture();
        givenCalculatedBonus(f, BigDecimal.valueOf(20));
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspaceId() + "/payroll/payments")
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(body(f, 100, 50, 150)))
                .andExpect(status().isBadRequest())
                .andExpect(content -> assertTrue(content.getResponse().getContentAsString().contains("\"code\":1344")));
        assertTrue(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(f.editorId(), 8, 2026, f.workspaceId()).isEmpty());
    }

    // Boundary — exactly zero on all three fields must succeed: @DecimalMin("0") is inclusive, and
    // 0 == 0 + 0 passes the cross-field check.
    @Test
    void confirmPayment_allZero_succeeds() throws Exception {
        Fixture f = newFixture();
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspaceId() + "/payroll/payments")
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(body(f, 0, 0, 0)))
                .andExpect(status().isOk());
        assertTrue(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(f.editorId(), 8, 2026, f.workspaceId()).isPresent());
    }

    // Boundary — fractional cents must still satisfy the cross-field check exactly (BigDecimal scale
    // differences, e.g. "120.00" vs "120", must not make an otherwise-correct sum look invalid).
    @Test
    void confirmPayment_fractionalAmountsSummingExactly_succeeds() throws Exception {
        Fixture f = newFixture();
        givenCalculatedBonus(f, new BigDecimal("19.75"));
        String requestBody = "{\"userId\":\"" + f.editorId() + "\",\"baseSalary\":100.25,\"bonus\":19.75,\"totalAmount\":120.00}";
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspaceId() + "/payroll/payments")
                        .with(csrf()).header("Authorization", f.adminBearer())
                        .contentType("application/json").content(requestBody))
                .andExpect(status().isOk());
    }
}
