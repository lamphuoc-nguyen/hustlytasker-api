package xyz.hustlytasker.payroll;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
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
import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F13 Giai đoạn D — generic-denial IDOR check across all 8 F13 endpoints, same shape as
 * {@code TaskIdorIntegrationTest}: a caller with ZERO relationship to a foreign-but-real id must get a
 * byte-identical response to one using a random UUID, so the response itself never reveals whether the
 * resource exists.
 *
 * <p>The 5 {@code /workspaces/{workspaceId}/payroll...} endpoints all gate on
 * {@code workspaceAccessService.verifyAccess} FIRST (WORKSPACE_ACCESS_DENIED, 1103, generic by
 * construction — same property Task's workspace endpoints already have). The 2
 * {@code /profiles/{profileId}/bonus-config} endpoints gate on {@code profileAccessService.verifyAccess}
 * (PROFILE_ACCESS_DENIED, 1102, same generic shape). {@code GET .../payroll} (cluster 1) is the one case
 * that needed an actual code fix to reach this property — see {@code PayrollQueryServiceImpl}'s
 * normalization of {@code resolveProfileId}/{@code verifyAccess} failures, found writing this test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PayrollIdorIntegrationTest {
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
    @Autowired private xyz.hustlytasker.payroll.repository.PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private ObjectMapper objectMapper;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    @Test
    void workspaceScopedEndpoints_foreignWorkspaceIdVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("f13_idor_intruder_" + UUID.randomUUID());
        String token = bearerFor(intruder);

        User victimAdmin = newUser("f13_idor_victim_admin_" + UUID.randomUUID());
        Profile victimProfile = profileRepository.save(Profile.builder().name("F13IdorVictimProfile_" + UUID.randomUUID()).build());
        Workspace victimWs = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 F13IdorVictim_" + UUID.randomUUID()).profileId(victimProfile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(victimAdmin.getId()).workspaceId(victimWs.getId()).role(WorkspaceRole.ADMIN).build()));

        String foreignWorkspaceId = victimWs.getId();
        String randomWorkspaceId = UUID.randomUUID().toString();
        // Payroll period round A: the money routes name a period of the workspace. A real one of the victim's.
        String periodId = payrollPeriodRepository.save(xyz.hustlytasker.payroll.entity.PayrollPeriod.builder()
                .workspaceId(victimWs.getId()).profileId(victimProfile.getId()).name("October 2026").build()).getId();
        String foreignPeriod = "/api/v1/workspaces/" + foreignWorkspaceId + "/payroll/periods/" + periodId;
        String randomPeriod = "/api/v1/workspaces/" + randomWorkspaceId + "/payroll/periods/" + periodId;

        // A. GET …/payroll/periods/{periodId} — the Salary page, profile-ADMIN guard (D9's two-step resolve+verify,
        // normalized by the fix made alongside this test).
        verifyIdorProtection(
                get(foreignPeriod).header("Authorization", token),
                get(randomPeriod).header("Authorization", token),
                403, 1103
        );

        // B. GET …/payroll/periods/{periodId}/discrepancies — same guard.
        verifyIdorProtection(
                get(foreignPeriod + "/discrepancies").header("Authorization", token),
                get(randomPeriod + "/discrepancies").header("Authorization", token),
                403, 1103
        );

        // C. POST …/payroll/periods/{periodId}/payments — body must pass @Valid so the request actually reaches the
        // service's guard, not bean validation.
        String paymentBody = objectMapper.writeValueAsString(Map.of("userId", victimAdmin.getId()));
        verifyIdorProtection(
                post(foreignPeriod + "/payments")
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(paymentBody),
                post(randomPeriod + "/payments")
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(paymentBody),
                403, 1103
        );

        // D. DELETE …/payroll/periods/{periodId}/payments/{targetUserId}
        String revertBody = objectMapper.writeValueAsString(Map.of("reason", "probe"));
        verifyIdorProtection(
                delete(foreignPeriod + "/payments/" + victimAdmin.getId())
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(revertBody),
                delete(randomPeriod + "/payments/" + victimAdmin.getId())
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(revertBody),
                403, 1103
        );

        // E. POST …/payroll/periods/{periodId}/adjustments
        String adjustmentBody = objectMapper.writeValueAsString(Map.of(
                "userId", victimAdmin.getId(), "amountVnd", 100, "reason", "probe"));
        verifyIdorProtection(
                post(foreignPeriod + "/adjustments")
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(adjustmentBody),
                post(randomPeriod + "/adjustments")
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(adjustmentBody),
                403, 1103
        );

        // F. DELETE …/payroll/periods/{periodId}/adjustments/{itemId}
        verifyIdorProtection(
                delete(foreignPeriod + "/adjustments/" + UUID.randomUUID()).with(csrf()).header("Authorization", token),
                delete(randomPeriod + "/adjustments/" + UUID.randomUUID()).with(csrf()).header("Authorization", token),
                403, 1103
        );

        // G. GET …/payroll/me/pending — membership guard.
        verifyIdorProtection(
                get("/api/v1/workspaces/" + foreignWorkspaceId + "/payroll/me/pending").header("Authorization", token),
                get("/api/v1/workspaces/" + randomWorkspaceId + "/payroll/me/pending").header("Authorization", token),
                403, 1103
        );
    }

    @Test
    void profileScopedBonusConfigEndpoints_foreignProfileIdVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("f13_idor_profile_intruder_" + UUID.randomUUID());
        String token = bearerFor(intruder);

        Profile victimProfile = profileRepository.save(Profile.builder().name("F13IdorBonusConfigVictim_" + UUID.randomUUID()).build());
        String foreignProfileId = victimProfile.getId();
        String randomProfileId = UUID.randomUUID().toString();

        // A. GET /api/v1/profiles/{profileId}/bonus-config
        verifyIdorProtection(
                get("/api/v1/profiles/" + foreignProfileId + "/bonus-config").header("Authorization", token),
                get("/api/v1/profiles/" + randomProfileId + "/bonus-config").header("Authorization", token),
                403, 1102
        );

        // B. PATCH /api/v1/profiles/{profileId}/bonus-config
        // Payroll period round A: the body is the tier list.
        String updateBody = objectMapper.writeValueAsString(Map.of(
                "tiers", java.util.List.of(Map.of("rank", 1, "enabled", true, "percent", 10))));
        verifyIdorProtection(
                patch("/api/v1/profiles/" + foreignProfileId + "/bonus-config")
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(updateBody),
                patch("/api/v1/profiles/" + randomProfileId + "/bonus-config")
                        .with(csrf()).header("Authorization", token).contentType("application/json").content(updateBody),
                403, 1102
        );
    }

    private void verifyIdorProtection(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder requestForForeign,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder requestForRandom,
            int expectedHttpStatus,
            int expectedErrorCode
    ) throws Exception {
        var resultForeign = mockMvc.perform(requestForForeign)
                .andExpect(status().is(expectedHttpStatus))
                .andReturn();
        var resultRandom = mockMvc.perform(requestForRandom)
                .andExpect(status().is(expectedHttpStatus))
                .andReturn();

        String contentForeign = resultForeign.getResponse().getContentAsString();
        String contentRandom = resultRandom.getResponse().getContentAsString();

        Assertions.assertTrue(contentForeign.contains("\"code\":" + expectedErrorCode),
                "Phản hồi phải chứa mã lỗi " + expectedErrorCode + " nhưng nhận được: " + contentForeign);
        Assertions.assertEquals(contentForeign, contentRandom,
                "Phản hồi khi dùng ID ngoại lai và ID ngẫu nhiên phải giống hệt nhau từng byte.");
    }
}
