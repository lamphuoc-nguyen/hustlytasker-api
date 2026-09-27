package xyz.hustlytasker.mcp;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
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
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BG7 B — API quản lý token MCP ({@code /api/v1/profiles/{profileId}/mcp-tokens}): D-BG7-4 (plaintext một lần, lưu hash),
 * D-BG7-9 (mọi thành viên tự tạo, trần 5 token còn hiệu lực, OWNER/ADMIN xem + thu hồi mọi token), D-BG7-10 / Q-BG7-1
 * (phạm vi bắt buộc chọn, hạn 30/90/365 mặc định 90), D-BG7-17 (gate {@code MCP} lúc tạo). Lượt đỏ: mọi route 404.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class McpTokenIntegrationTest {

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";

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
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired McpAccessTokenRepository tokenRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;

    @AfterEach
    void restore() {
        billingProperties.setEnforcementStart("");
    }

    @Test
    void createReturnsThePlaintextOnceAndStoresOnlyItsHash() throws Exception {
        Profile p = profile("b6_plain");
        User u = member(p, "b6_plain_u", ProfileRole.USER);
        u.setSessionVersion(3);
        userRepository.save(u);

        String body = create(u, p, "Claude Code laptop", "READ_WRITE", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.meta.scope").value("READ_WRITE"))
                .andExpect(jsonPath("$.data.meta.status").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(body, "$.data.token");
        String id = JsonPath.read(body, "$.data.meta.id");

        assertTrue(token.startsWith(McpTokens.PREFIX), token);
        assertEquals(McpTokens.PREFIX.length() + 43, token.length(), "32 byte base64url không padding");
        McpAccessToken row = tokenRepository.findById(id).orElseThrow();
        assertEquals(McpTokens.hash(token), row.getTokenHash());
        assertNotEquals(token, row.getTokenHash());
        assertEquals(McpTokens.PREFIX + "..." + token.substring(token.length() - 4), row.getDisplayHint());
        assertEquals(3, row.getSessionVersion(), "chụp User.sessionVersion lúc tạo (D-BG7-5)");
        assertEquals(u.getId(), row.getUserId());
        assertEquals(p.getId(), row.getProfileId());

        String list = listMine(u, p).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].displayHint").value(row.getDisplayHint()))
                .andReturn().getResponse().getContentAsString();
        assertFalse(list.contains(token), "danh sách không bao giờ mang plaintext");
        assertFalse(list.contains(row.getTokenHash()), "danh sách không bao giờ mang hash");
        assertFalse(list.contains("\"token\""), "danh sách không có trường token");
    }

    @Test
    void expiryDefaultsToNinetyDaysAndOnlyAcceptsThirtyNinetyOrOneYear() throws Exception {
        Profile p = profile("b6_exp");
        User u = member(p, "b6_exp_u", ProfileRole.USER);

        assertExpiryDays(create(u, p, "default", "READ", null), 90);
        assertExpiryDays(create(u, p, "thirty", "READ", 30), 30);
        assertExpiryDays(create(u, p, "year", "READ", 365), 365);

        create(u, p, "week", "READ", 7).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1418));
        create(u, p, "forever", "READ", 0).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1418));
        assertEquals(3, tokenRepository.findByUserIdAndProfileIdOrderByCreatedAtDesc(u.getId(), p.getId()).size());
    }

    @Test
    void scopeMustBeChosenExplicitly() throws Exception {
        Profile p = profile("b6_scope");
        User u = member(p, "b6_scope_u", ProfileRole.USER);

        mockMvc.perform(post(base(p)).with(csrf()).header("Authorization", bearer(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"no scope\"}"))
                .andExpect(status().isBadRequest());
        create(u, p, "read", "READ", null).andExpect(status().isOk()).andExpect(jsonPath("$.data.meta.scope").value("READ"));
        assertEquals(1, tokenRepository.findByUserIdAndProfileIdOrderByCreatedAtDesc(u.getId(), p.getId()).size());
    }

    @Test
    void theSixthLiveTokenIsRefusedButRevokedAndExpiredOnesDoNotCount() throws Exception {
        Profile p = profile("b6_cap");
        User u = member(p, "b6_cap_u", ProfileRole.USER);
        LocalDateTime now = LocalDateTime.now();
        tokenRepository.save(seedToken(u, p, now.minusDays(40), now.minusDays(10), null));        // hết hạn
        tokenRepository.save(seedToken(u, p, now.minusDays(1), now.plusDays(89), now.minusHours(1))); // đã thu hồi

        for (int i = 1; i <= 5; i++) {
            create(u, p, "t" + i, "READ", null).andExpect(status().isOk());
        }
        create(u, p, "t6", "READ", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1417));
    }

    @Test
    void twoConcurrentCreatesAtFourLiveTokensLetExactlyOneThrough() throws Exception {
        Profile p = profile("b6_race");
        User u = member(p, "b6_race_u", ProfileRole.USER);
        for (int i = 1; i <= 4; i++) {
            create(u, p, "t" + i, "READ", null).andExpect(status().isOk());
        }

        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String name = "race" + i;
                results.add(pool.submit(() -> {
                    go.await();
                    return create(u, p, name, "READ", null).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) {
                statuses.add(f.get());
            }
            assertEquals(1, statuses.stream().filter(s -> s == 200).count(), "đúng một lượt lọt: " + statuses);
            assertEquals(1, statuses.stream().filter(s -> s == 409).count(), "lượt còn lại 1417: " + statuses);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(5, tokenRepository.countActive(u.getId(), p.getId(), LocalDateTime.now()));
    }

    @Test
    void creatingNeedsTheMcpFeatureOnceEnforcedButListingAndRevokingDoNot() throws Exception {
        Profile studio = profile("b6_studio");
        User u = member(studio, "b6_studio_u", ProfileRole.OWNER);
        String id = JsonPath.read(create(u, studio, "before", "READ", null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.meta.id");

        seedSubscription(studio, PlanCode.STUDIO);
        billingProperties.setEnforcementStart(ENFORCED_SINCE);

        create(u, studio, "after", "READ", null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1272));
        listMine(u, studio).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
        revokeMine(u, studio, id).andExpect(status().isOk());
        assertNotNull(tokenRepository.findById(id).orElseThrow().getRevokedAt(), "hạ gói vẫn thu hồi được token cũ");

        Profile agency = profile("b6_agency");
        User a = member(agency, "b6_agency_u", ProfileRole.USER);
        seedSubscription(agency, PlanCode.AGENCY);
        create(a, agency, "agency", "READ_WRITE", 365).andExpect(status().isOk());
    }

    @Test
    void membersSeeOnlyTheirOwnTokensAndOnlyProfileAdminsSeeAll() throws Exception {
        Profile p = profile("b6_admin");
        User owner = member(p, "b6_admin_owner", ProfileRole.OWNER);
        User admin = member(p, "b6_admin_admin", ProfileRole.ADMIN);
        User alice = member(p, "b6_admin_alice", ProfileRole.USER);
        User bob = member(p, "b6_admin_bob", ProfileRole.USER);
        create(alice, p, "alice", "READ", null).andExpect(status().isOk());
        create(bob, p, "bob", "READ_WRITE", null).andExpect(status().isOk());

        listMine(alice, p).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].name").value("alice"))
                .andExpect(jsonPath("$.data[0].ownerUserId").doesNotExist());
        mockMvc.perform(get(base(p) + "/all").header("Authorization", bearer(alice)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));

        for (User boss : List.of(owner, admin)) {
            String all = mockMvc.perform(get(base(p) + "/all").header("Authorization", bearer(boss)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(2))
                    .andReturn().getResponse().getContentAsString();
            List<String> owners = JsonPath.read(all, "$.data[*].ownerUsername");
            assertTrue(owners.contains(alice.getUsername()) && owners.contains(bob.getUsername()), all);
            assertFalse(all.contains("tokenHash"), all);
        }
    }

    @Test
    void aProfileAdminCanRevokeAnyTokenButAMemberCannotRevokeSomeoneElses() throws Exception {
        Profile p = profile("b6_revoke");
        User admin = member(p, "b6_revoke_admin", ProfileRole.ADMIN);
        User alice = member(p, "b6_revoke_alice", ProfileRole.USER);
        User bob = member(p, "b6_revoke_bob", ProfileRole.USER);
        String bobs = JsonPath.read(create(bob, p, "bob", "READ", null).andReturn().getResponse().getContentAsString(), "$.data.meta.id");

        revokeMine(alice, p, bobs).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1416));
        mockMvc.perform(delete(base(p) + "/all/" + bobs).with(csrf()).header("Authorization", bearer(alice)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
        assertNull(tokenRepository.findById(bobs).orElseThrow().getRevokedAt());

        mockMvc.perform(delete(base(p) + "/all/" + bobs).with(csrf()).header("Authorization", bearer(admin)))
                .andExpect(status().isOk());
        McpAccessToken row = tokenRepository.findById(bobs).orElseThrow();
        assertNotNull(row.getRevokedAt());
        assertEquals(admin.getId(), row.getRevokedByUserId());
        listMine(bob, p).andExpect(jsonPath("$.data[0].status").value("REVOKED"));
    }

    @Test
    void revokingTwiceChangesNothingTheSecondTimeAndAuditsOnce() throws Exception {
        Profile p = profile("b6_twice");
        User u = member(p, "b6_twice_u", ProfileRole.USER);
        String id = JsonPath.read(create(u, p, "x", "READ", null).andReturn().getResponse().getContentAsString(), "$.data.meta.id");

        revokeMine(u, p, id).andExpect(status().isOk());
        LocalDateTime first = tokenRepository.findById(id).orElseThrow().getRevokedAt();
        revokeMine(u, p, id).andExpect(status().isOk());
        assertEquals(first, tokenRepository.findById(id).orElseThrow().getRevokedAt());

        List<AuditLog> rows = auditLogRepository.findAll().stream().filter(a -> id.equals(a.getTargetId())).toList();
        assertEquals(1, rows.stream().filter(a -> "mcp_token.created".equals(a.getAction())).count(), rows.toString());
        assertEquals(1, rows.stream().filter(a -> "mcp_token.revoked".equals(a.getAction())).count(), rows.toString());
        assertTrue(rows.stream().allMatch(a -> u.getId().equals(a.getActorUserId()) && p.getId().equals(a.getProfileId())));
    }

    @Test
    void aTokenBelongsToOneProfileOnly() throws Exception {
        Profile a = profile("b6_pa");
        Profile b = profile("b6_pb");
        User u = member(a, "b6_both", ProfileRole.USER);
        grant(b, u, ProfileRole.USER);
        String inA = JsonPath.read(create(u, a, "in A", "READ", null).andReturn().getResponse().getContentAsString(), "$.data.meta.id");

        listMine(u, b).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        revokeMine(u, b, inA).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1416));
        assertNull(tokenRepository.findById(inA).orElseThrow().getRevokedAt());
    }

    @Test
    void outsidersAndClientRoleCannotCreate() throws Exception {
        Profile p = profile("b6_out");
        User outsider = newUser("b6_outsider");
        User client = member(p, "b6_client", ProfileRole.CLIENT);

        create(outsider, p, "x", "READ", null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
        create(client, p, "x", "READ", null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
        assertEquals(0, tokenRepository.findByProfileIdOrderByCreatedAtDesc(p.getId()).size());
    }

    /**
     * BG7 F2 (/security-review): một admin hệ thống đang đóng vai không được đúc token MCP cho nạn nhân — token sống tới 365 ngày,
     * sống qua revert (revert không tăng {@code sessionVersion}) và qua việc admin bị hạ quyền, mọi lượt gọi sau đó đứng tên nạn
     * nhân với {@code impersonatorId = null}. Cùng luật {@code IMPERSONATE_ACTION_BLOCKED} với đổi mật khẩu / sửa hồ sơ. Xem vẫn được.
     */
    @Test
    void anImpersonationSessionCannotCreateATokenForItsTarget() throws Exception {
        Profile p = profile("f2_imp");
        User victim = member(p, "f2_imp_victim", ProfileRole.USER);
        User sysAdmin = newUser("f2_imp_admin");
        String impersonating = "Bearer " + jwtUtil.generateAccessToken(victim.getId(), victim.getRole().name(),
                victim.getSessionVersion(), null, sysAdmin.getId());

        mockMvc.perform(post(base(p)).with(csrf()).header("Authorization", impersonating)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\",\"scope\":\"READ_WRITE\",\"expiresInDays\":365}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1252));
        assertEquals(0, tokenRepository.findByProfileIdOrderByCreatedAtDesc(p.getId()).size());

        mockMvc.perform(get(base(p)).header("Authorization", impersonating)).andExpect(status().isOk());
        create(victim, p, "own", "READ", null).andExpect(status().isOk());
    }

    @Test
    void expiredTokensAreListedAsExpired() throws Exception {
        Profile p = profile("b6_listexp");
        User u = member(p, "b6_listexp_u", ProfileRole.USER);
        LocalDateTime now = LocalDateTime.now();
        tokenRepository.save(seedToken(u, p, now.minusDays(40), now.minusDays(10), null));

        listMine(u, p).andExpect(jsonPath("$.data[0].status").value("EXPIRED"));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private static String base(Profile p) {
        return "/api/v1/profiles/" + p.getId() + "/mcp-tokens";
    }

    private String bearer(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    private ResultActions create(User u, Profile p, String name, String scope, Integer days) throws Exception {
        String json = "{\"name\":\"" + name + "\",\"scope\":\"" + scope + "\""
                + (days == null ? "" : ",\"expiresInDays\":" + days) + "}";
        return mockMvc.perform(post(base(p)).with(csrf()).header("Authorization", bearer(u))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions listMine(User u, Profile p) throws Exception {
        return mockMvc.perform(get(base(p)).header("Authorization", bearer(u)));
    }

    private ResultActions revokeMine(User u, Profile p, String id) throws Exception {
        return mockMvc.perform(delete(base(p) + "/" + id).with(csrf()).header("Authorization", bearer(u)));
    }

    private void assertExpiryDays(ResultActions created, int days) throws Exception {
        String body = created.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        McpAccessToken row = tokenRepository.findById(JsonPath.<String>read(body, "$.data.meta.id")).orElseThrow();
        assertEquals(Duration.ofDays(days), Duration.between(row.getCreatedAt(), row.getExpiresAt()));
    }

    private Profile profile(String tag) {
        return profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
    }

    private User member(Profile p, String tag, ProfileRole role) {
        User u = newUser(tag);
        grant(p, u, role);
        return u;
    }

    private void grant(Profile p, User u, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(u.getId()).profileId(p.getId()).role(role).build());
    }

    private User newUser(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private McpAccessToken seedToken(User u, Profile p, LocalDateTime created, LocalDateTime expires, LocalDateTime revoked) {
        String token = McpTokens.generate();
        return McpAccessToken.builder().userId(u.getId()).profileId(p.getId()).name("seed")
                .tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(McpTokenScope.READ)
                .sessionVersion(0).createdAt(created).expiresAt(expires).revokedAt(revoked).build();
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
