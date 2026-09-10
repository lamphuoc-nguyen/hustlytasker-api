package xyz.hustlytasker.billing;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F17 Giai đoạn F — IDOR (khuôn G3 {@code TaskIdorIntegrationTest}): người của profile A không đọc/đổi được thuê bao
 * của profile B qua bất kỳ endpoint {@code /api/v1/profiles/{profileId}/billing/**} nào, và phản hồi cho "profile
 * của người khác" phải giống HỆT từng byte phản hồi cho "UUID bịa" (cùng 1102) — không có oracle nào tiết lộ
 * profile B tồn tại hay có gói. Nửa sau: mọi endpoint {@code /api/v1/admin/billing/**} từ USER thường ⇒ 403 chung.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class BillingIdorIntegrationTest {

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
    @Autowired ObjectMapper objectMapper;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository memberRepository;

    @Test
    void everyProfileScopedBillingEndpointIsIdorSafeForAForeignProfile() throws Exception {
        User intruder = newUser("bidor_intruder", UserRole.USER);
        Profile mine = newProfile();
        grant(intruder, mine, ProfileRole.OWNER);

        User victim = newUser("bidor_victim", UserRole.USER);
        Profile theirs = newProfile();
        grant(victim, theirs, ProfileRole.OWNER);
        PlanSubscription sub = subscriptionRepository.save(PlanSubscription.builder().ownerProfileId(theirs.getId())
                .planCode(PlanCode.AGENCY).status(SubscriptionStatus.ACTIVE).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(LocalDateTime.now().minusDays(1)).currentPeriodEnd(LocalDateTime.now().plusDays(29)).build());
        memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(sub.getId()).profileId(theirs.getId()).addedAt(LocalDateTime.now()).build());

        String token = bearer(intruder);
        String foreign = theirs.getId();
        String random = UUID.randomUUID().toString();
        // G1: trial/checkout/change-plan/cancel/pool chia chung ngân sách 10/giờ/user — 12 endpoint × 2 lượt gọi vượt
        // ngân sách của MỘT kẻ xâm nhập (429 che mất 1102). Nửa sau đi bằng kẻ xâm nhập thứ hai, cùng quyền trên A.
        User intruder2 = newUser("bidor_intruder2", UserRole.USER);
        grant(intruder2, mine, ProfileRole.OWNER);
        String token2 = bearer(intruder2);

        List<Function<String, MockHttpServletRequestBuilder>> endpoints = List.of(
                pid -> get(base(pid) + "/entitlements"),
                pid -> get(base(pid) + "/usage"),
                pid -> get(base(pid) + "/subscription"),
                pid -> get(base(pid) + "/events"),
                pid -> get(base(pid) + "/portal-url"),
                pid -> post(base(pid) + "/trial").with(csrf()).contentType("application/json")
                        .content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH"))),
                pid -> post(base(pid) + "/checkout").with(csrf()).contentType("application/json")
                        .content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH"))),
                pid -> post(base(pid) + "/change-plan").with(csrf()).contentType("application/json")
                        .content(json(Map.of("planCode", "SCALE", "billingInterval", "MONTH")))
        );
        for (Function<String, MockHttpServletRequestBuilder> ep : endpoints) {
            verifyIdor(ep.apply(foreign).header("Authorization", token), ep.apply(random).header("Authorization", token), 403, 1102);
        }
        List<Function<String, MockHttpServletRequestBuilder>> endpoints2 = List.of(
                pid -> post(base(pid) + "/cancel").with(csrf()),
                pid -> post(base(pid) + "/redeem").with(csrf()).contentType("application/json")
                        .content(json(Map.of("code", "ABCDEFGH2345"))),
                pid -> post(base(pid) + "/pool/members").with(csrf()).contentType("application/json")
                        .content(json(Map.of("profileId", mine.getId()))),
                pid -> delete(base(pid) + "/pool/members/" + mine.getId()).with(csrf())
        );
        for (Function<String, MockHttpServletRequestBuilder> ep : endpoints2) {
            verifyIdor(ep.apply(foreign).header("Authorization", token2), ep.apply(random).header("Authorization", token2), 403, 1102);
        }

        // Chủ profile A gắn profile B (không phải của mình) vào pool của A ⇒ cùng 1102, và B không bị chạm.
        PlanSubscription minePlan = subscriptionRepository.save(PlanSubscription.builder().ownerProfileId(mine.getId())
                .planCode(PlanCode.SCALE).status(SubscriptionStatus.ACTIVE).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(LocalDateTime.now().minusDays(1)).currentPeriodEnd(LocalDateTime.now().plusDays(29)).build());
        memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(minePlan.getId()).profileId(mine.getId()).addedAt(LocalDateTime.now()).build());
        verifyIdor(
                post(base(mine.getId()) + "/pool/members").with(csrf()).header("Authorization", token).contentType("application/json")
                        .content(json(Map.of("profileId", foreign))),
                post(base(mine.getId()) + "/pool/members").with(csrf()).header("Authorization", token).contentType("application/json")
                        .content(json(Map.of("profileId", random))),
                403, 1102);
        Assertions.assertEquals(sub.getId(), subscriptionRepository.findByMemberProfileId(foreign).orElseThrow().getId(), "B vẫn ở pool của chính B");

        // Thành viên thường (USER) của B đọc được entitlements nhưng KHÔNG thấy/đổi được thuê bao (OWNER-only).
        User member = newUser("bidor_member", UserRole.USER);
        grant(member, theirs, ProfileRole.USER);
        mockMvc.perform(get(base(foreign) + "/entitlements").header("Authorization", bearer(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.planCode").value("AGENCY"));
        for (String path : List.of("/subscription", "/events", "/portal-url")) {
            mockMvc.perform(get(base(foreign) + path).header("Authorization", bearer(member)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
        }
        mockMvc.perform(post(base(foreign) + "/cancel").with(csrf()).header("Authorization", bearer(member)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
        Assertions.assertEquals(SubscriptionStatus.ACTIVE, subscriptionRepository.findById(sub.getId()).orElseThrow().getStatus());

        // Không đăng nhập ⇒ 401 ở mọi endpoint.
        mockMvc.perform(get(base(foreign) + "/entitlements")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(base(foreign) + "/cancel").with(csrf())).andExpect(status().isUnauthorized());
    }

    @Test
    void adminBillingEndpointsRejectOrdinaryUsersWithAGenericForbidden() throws Exception {
        User user = newUser("bidor_notadmin", UserRole.USER);
        Profile p = newProfile();
        grant(user, p, ProfileRole.OWNER);
        String token = bearer(user);
        String subId = UUID.randomUUID().toString();

        List<MockHttpServletRequestBuilder> calls = List.of(
                post("/api/v1/admin/billing/codes").with(csrf()).contentType("application/json")
                        .content(json(Map.of("planCode", "STUDIO", "durationDays", 7, "note", "x"))),
                get("/api/v1/admin/billing/codes"),
                post("/api/v1/admin/billing/codes/" + UUID.randomUUID() + "/revoke").with(csrf()),
                put("/api/v1/admin/billing/subscriptions/" + subId + "/override").with(csrf()).contentType("application/json")
                        .content(json(Map.of("seats", 5, "note", "x"))),
                delete("/api/v1/admin/billing/subscriptions/" + subId + "/override").with(csrf()),
                get("/api/v1/admin/billing/profiles/" + p.getId() + "/subscription"),
                get("/api/v1/admin/billing/transactions/unmatched")
        );
        for (MockHttpServletRequestBuilder call : calls) {
            mockMvc.perform(call.header("Authorization", token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(403));
        }
        // Admin thật: id bịa ⇒ 1268/404 (đã qua guard), không phải 403.
        User admin = newUser("bidor_admin", UserRole.ADMIN);
        // G1: limit ≤ 0 / quá lớn được kẹp, không 500.
        for (String q : List.of("0", "-5", "99999")) {
            mockMvc.perform(get("/api/v1/admin/billing/codes").param("limit", q).header("Authorization", bearer(admin))).andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/admin/billing/transactions/unmatched").param("limit", q).header("Authorization", bearer(admin))).andExpect(status().isOk());
            mockMvc.perform(get(base(p.getId()) + "/events").param("limit", q).header("Authorization", token)).andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/admin/billing/profiles/" + UUID.randomUUID() + "/subscription").header("Authorization", bearer(admin)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1268));
        mockMvc.perform(put("/api/v1/admin/billing/subscriptions/" + subId + "/override").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("seats", 5, "note", "x"))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1268));
    }

    @Test
    void thePlanCatalogRequiresLoginButNoProfile() throws Exception {
        mockMvc.perform(get("/api/v1/billing/plans")).andExpect(status().isUnauthorized());
        User user = newUser("bidor_plans", UserRole.USER);
        mockMvc.perform(get("/api/v1/billing/plans").header("Authorization", bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].code").value("STUDIO"));
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private void verifyIdor(MockHttpServletRequestBuilder forForeign, MockHttpServletRequestBuilder forRandom,
                            int expectedStatus, int expectedCode) throws Exception {
        String a = mockMvc.perform(forForeign).andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        String b = mockMvc.perform(forRandom).andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        Assertions.assertTrue(a.contains("\"code\":" + expectedCode), "phải chứa mã " + expectedCode + ": " + a);
        Assertions.assertEquals(a, b, "profile của người khác và UUID bịa phải cho phản hồi giống hệt từng byte");
    }

    private static String base(String profileId) {
        return "/api/v1/profiles/" + profileId + "/billing";
    }

    private String json(Map<String, ?> body) {
        return objectMapper.writeValueAsString(body);
    }

    private User newUser(String tag, UserRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").role(role).sessionVersion(0).build());
    }

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("F17IDOR_" + UUID.randomUUID()).build());
    }

    private void grant(User u, Profile p, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(u.getId()).profileId(p.getId()).role(role).build());
    }

    private String bearer(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }
}
