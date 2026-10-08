package xyz.hustlytasker.mcp;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BG7 C — {@code /api/mcp}: chain riêng (D-BG7-3), kiểm token mỗi request (D-BG7-5), gate {@code MCP} (D-BG7-17), rate limit
 * (D-BG7-12), ánh xạ lỗi (D-BG7-8), vá BG7-F2 (cookie web không được ghi đè người gọi MCP), tool {@code whoami}.
 * Lượt đỏ: chưa có endpoint/filter ⇒ token MCP bị filter JWT từ chối (401) và route không có.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class McpEndpointIntegrationTest {

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";
    private static final int CALLS_PER_MINUTE = 6;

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
        registry.add("app.mcp.calls-per-minute", () -> CALLS_PER_MINUTE);
    }

    /** Hai tool chỉ có trong test: ghim cách lỗi nghiệp vụ và lỗi lạ đi ra ngoài (D-BG7-8, A1-8). */
    @TestConfiguration
    static class TestTools {
        @Bean
        McpTool testBusinessError() {
            return tool("test_business_error", ctx -> {
                throw new AppException(ErrorCode.MCP_TOKEN_NOT_FOUND);
            });
        }

        @Bean
        McpTool testUnexpectedError() {
            return tool("test_unexpected_error", ctx -> {
                throw new IllegalStateException("SECRET-INTERNAL-DETAIL select * from \"User\"");
            });
        }

        private static McpTool tool(String name, java.util.function.Function<McpCallContext, Object> body) {
            return new McpTool() {
                public String name() { return name; }
                public String description() { return "test only"; }
                public Map<String, Object> inputSchema() { return Map.of("type", "object", "properties", Map.of()); }
                public boolean readOnly() { return true; }
                public Object call(McpCallContext context) { return body.apply(context); }
            };
        }
    }

    @MockitoBean JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired McpAccessTokenRepository tokenRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;

    @AfterEach
    void restore() {
        billingProperties.setEnforcementStart("");
    }

    static final String INIT = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"it","version":"1"}}}""";
    static final String INITIALIZED = """
            {"jsonrpc":"2.0","method":"notifications/initialized"}""";
    static final String LIST = """
            {"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""";

    static String call(String tool) {
        return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":{}}}";
    }

    // ---- xác thực + vòng đời token (D-BG7-5) ------------------------------------------------------------------

    @Test
    void aValidTokenRunsTheWholeHandshakeAndWhoamiReportsTheTokenOwner() throws Exception {
        Fixture f = fixture("c_ok", McpTokenScope.READ_WRITE);

        mcp(f.token, INIT).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.serverInfo.name").value("hustlytasker"))
                .andExpect(jsonPath("$.result.capabilities.tools").exists());
        mcp(f.token, INITIALIZED).andExpect(status().isAccepted());
        String list = mcp(f.token, LIST).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> names = JsonPath.read(list, "$.result.tools[*].name");
        assertTrue(names.contains("whoami"), list);
        assertEquals(List.of(true), JsonPath.read(list, "$.result.tools[?(@.name == 'whoami')].annotations.readOnlyHint"));

        mcp(f.token, call("whoami")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.structuredContent.userId").value(f.user.getId()))
                .andExpect(jsonPath("$.result.structuredContent.username").value(f.user.getUsername()))
                .andExpect(jsonPath("$.result.structuredContent.profileId").value(f.profile.getId()))
                .andExpect(jsonPath("$.result.structuredContent.profileName").value(f.profile.getName()))
                .andExpect(jsonPath("$.result.structuredContent.scope").value("READ_WRITE"));
    }

    @Test
    void noTokenAWrongTokenOrAWebJwtGet401WithABearerChallenge() throws Exception {
        Fixture f = fixture("c_401", McpTokenScope.READ);

        raw(post("/api/mcp").content(INIT)).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")));
        mcp(McpTokens.generate(), INIT).andExpect(status().isUnauthorized());
        mcp("not-an-mcp-token", INIT).andExpect(status().isUnauthorized());
        mcp(jwt(f.user), INIT).andExpect(status().isUnauthorized());
    }

    @Test
    void revokedAndExpiredTokensAreDead() throws Exception {
        Fixture revoked = fixture("c_rev", McpTokenScope.READ);
        McpAccessToken row = tokenRepository.findById(revoked.tokenId).orElseThrow();
        row.setRevokedAt(LocalDateTime.now());
        tokenRepository.save(row);
        mcp(revoked.token, INIT).andExpect(status().isUnauthorized());

        Fixture expired = fixture("c_exp", McpTokenScope.READ, LocalDateTime.now().minusDays(91), LocalDateTime.now().minusDays(1));
        mcp(expired.token, INIT).andExpect(status().isUnauthorized());
    }

    @Test
    void changingThePasswordOrLockingTheUserKillsTheToken() throws Exception {
        Fixture pw = fixture("c_pw", McpTokenScope.READ);
        mcp(pw.token, INIT).andExpect(status().isOk());
        pw.user.setSessionVersion(pw.user.getSessionVersion() + 1);
        userRepository.save(pw.user);
        mcp(pw.token, INIT).andExpect(status().isUnauthorized());

        Fixture locked = fixture("c_lock", McpTokenScope.READ);
        locked.user.setLockedUntil(LocalDateTime.now().plusHours(1));
        userRepository.save(locked.user);
        mcp(locked.token, INIT).andExpect(status().isUnauthorized());
    }

    @Test
    void losingProfileAccessOrTrashingTheProfileKillsTheToken() throws Exception {
        Fixture removed = fixture("c_rm", McpTokenScope.READ);
        profileAccessRepository.delete(removed.access);
        mcp(removed.token, INIT).andExpect(status().isUnauthorized());

        Fixture trashed = fixture("c_trash", McpTokenScope.READ);
        trashed.profile.setStatus(ProfileStatus.SOFT_DELETED);
        profileRepository.save(trashed.profile);
        mcp(trashed.token, INIT).andExpect(status().isUnauthorized());

        // Tạo token lúc còn là USER, sau đó bị hạ xuống CLIENT (vai trò khách) ⇒ token chết theo.
        Fixture demoted = fixture("c_demoted", McpTokenScope.READ);
        mcp(demoted.token, INIT).andExpect(status().isOk());
        demoted.access.setRole(ProfileRole.CLIENT);
        profileAccessRepository.save(demoted.access);
        mcp(demoted.token, INIT).andExpect(status().isUnauthorized());
    }

    // ---- gate gói (D-BG7-17) -----------------------------------------------------------------------------------

    @Test
    void aPlanWithoutMcpGets1272AndALockedProfileGets1271OnceEnforced() throws Exception {
        Fixture studio = fixture("c_studio", McpTokenScope.READ);
        seedSubscription(studio.profile, PlanCode.STUDIO);
        Fixture none = fixture("c_none", McpTokenScope.READ);
        Fixture agency = fixture("c_agency", McpTokenScope.READ);
        seedSubscription(agency.profile, PlanCode.AGENCY);
        billingProperties.setEnforcementStart(ENFORCED_SINCE);

        mcp(studio.token, INIT).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1272));
        mcp(none.token, INIT).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1271));
        mcp(agency.token, INIT).andExpect(status().isOk());
    }

    // ---- ranh giới với app web (D-BG7-3, BG7-F2) ---------------------------------------------------------------

    @Test
    void aWebLoginCookieNeverOverridesTheTokenOwner() throws Exception {
        Fixture a = fixture("c_f2a", McpTokenScope.READ);
        Fixture b = fixture("c_f2b", McpTokenScope.READ);

        mcp(a.token, call("whoami"), new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, jwt(b.user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.structuredContent.userId").value(a.user.getId()));
        raw(post("/api/mcp").content(INIT).cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, jwt(b.user))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anMcpTokenOpensNothingOutsideApiMcp() throws Exception {
        Fixture f = fixture("c_outside", McpTokenScope.READ_WRITE);
        mockMvc.perform(get("/api/v1/profiles/" + f.profile.getId() + "/mcp-tokens").header("Authorization", "Bearer " + f.token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aForeignOriginIsRefusedAndNoCsrfTokenIsNeeded() throws Exception {
        Fixture f = fixture("c_origin", McpTokenScope.READ);
        raw(post("/api/mcp").content(INIT).header("Authorization", "Bearer " + f.token).header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden());
        mcp(f.token, INIT).andExpect(status().isOk()); // không .with(csrf())
    }

    @Test
    void getAndDeleteAre405SoClientsDoNotStartAnOAuthDance() throws Exception {
        Fixture f = fixture("c_get", McpTokenScope.READ);
        mockMvc.perform(get("/api/mcp").header("Authorization", "Bearer " + f.token).accept("text/event-stream"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/mcp")
                        .header("Authorization", "Bearer " + f.token))
                .andExpect(status().isMethodNotAllowed());
    }

    // ---- rate limit (D-BG7-12) + lastUsedAt ---------------------------------------------------------------------

    @Test
    void aTokenIsRateLimitedPerMinute() throws Exception {
        Fixture f = fixture("c_rate", McpTokenScope.READ);
        for (int i = 0; i < CALLS_PER_MINUTE; i++) {
            mcp(f.token, INIT).andExpect(status().isOk());
        }
        mcp(f.token, INIT).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));

        Fixture other = fixture("c_rate2", McpTokenScope.READ);
        mcp(other.token, INIT).andExpect(status().isOk()); // bucket theo token, không theo cả hệ thống
    }

    @Test
    void lastUsedAtIsStampedButNotRewrittenOnEveryCall() throws Exception {
        Fixture f = fixture("c_used", McpTokenScope.READ);
        assertNull(tokenRepository.findById(f.tokenId).orElseThrow().getLastUsedAt());
        mcp(f.token, INIT).andExpect(status().isOk());
        LocalDateTime first = tokenRepository.findById(f.tokenId).orElseThrow().getLastUsedAt();
        assertNotNull(first);
        mcp(f.token, INIT).andExpect(status().isOk());
        assertEquals(first, tokenRepository.findById(f.tokenId).orElseThrow().getLastUsedAt(), "trong 5 phút không ghi lại");
    }

    // ---- ánh xạ lỗi (D-BG7-8) ----------------------------------------------------------------------------------

    @Test
    void aBusinessErrorBecomesAToolErrorWithItsCode() throws Exception {
        Fixture f = fixture("c_berr", McpTokenScope.READ);
        mcp(f.token, call("test_business_error")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.structuredContent.code").value(1416))
                .andExpect(jsonPath("$.result.content[0].text").value(org.hamcrest.Matchers.startsWith("[1416]")));
    }

    @Test
    void anUnexpectedErrorNeverLeaksItsMessage() throws Exception {
        Fixture f = fixture("c_uerr", McpTokenScope.READ);
        String body = mcp(f.token, call("test_unexpected_error")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(true))
                .andReturn().getResponse().getContentAsString();
        assertFalse(body.contains("SECRET-INTERNAL-DETAIL"), body);
        assertFalse(body.contains("select"), body);
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private record Fixture(Profile profile, User user, ProfileAccess access, String token, String tokenId) {
    }

    private Fixture fixture(String tag, McpTokenScope scope) {
        return fixture(tag, scope, LocalDateTime.now().minusMinutes(1), LocalDateTime.now().plusDays(90));
    }

    private Fixture fixture(String tag, McpTokenScope scope, LocalDateTime created, LocalDateTime expires) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        ProfileAccess access = profileAccessRepository.save(ProfileAccess.builder()
                .userId(user.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        String token = McpTokens.generate();
        McpAccessToken row = tokenRepository.save(McpAccessToken.builder().userId(user.getId()).profileId(profile.getId())
                .name(tag).tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(scope)
                .sessionVersion(user.getSessionVersion()).createdAt(created).expiresAt(expires).build());
        return new Fixture(profile, user, access, token, row.getId());
    }

    private String jwt(User u) {
        return jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    private ResultActions mcp(String token, String body, Cookie... cookies) throws Exception {
        MockHttpServletRequestBuilder req = post("/api/mcp").header("Authorization", "Bearer " + token).content(body);
        if (cookies.length > 0) {
            req = req.cookie(cookies);
        }
        return raw(req);
    }

    private ResultActions raw(MockHttpServletRequestBuilder req) throws Exception {
        return mockMvc.perform(req.contentType(MediaType.APPLICATION_JSON).header("Accept", "application/json, text/event-stream"));
    }

    private void seedSubscription(Profile profile, PlanCode plan) {
        LocalDateTime now = LocalDateTime.now();
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profile.getId()).planCode(plan).status(SubscriptionStatus.ACTIVE).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(now.minusDays(5)).currentPeriodEnd(now.plusDays(25)).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profile.getId()).addedAt(now).build());
    }
}
