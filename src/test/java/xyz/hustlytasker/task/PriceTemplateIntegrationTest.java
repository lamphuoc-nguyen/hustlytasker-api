package xyz.hustlytasker.task;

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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.common.exception.ErrorCode;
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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** AF Giai đoạn G4 (OPEN_ITEMS N48 (4), D-AF-34) — mẫu giá {@code PriceTemplate}. Seed/kiểm bằng JDBC (lượt đỏ: mọi route 404). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PriceTemplateIntegrationTest {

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

    @Autowired private org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;
    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanRepository planRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";

    @Test
    void memberDoesNotSeeUsdAdminDoesOutsiderIsRefused() throws Exception {
        Tenant t = tenant("pt_list");
        User member = newUser("pt_list_member", UserRole.USER);
        join(member, t.ws(), WorkspaceRole.MEMBER);
        seed(t.ws(), "Short", 25d, 250000d, 1);
        seed(t.ws(), "Long", 50d, null, 0);

        list(t.admin(), t.ws())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].name").value("Long"))
                .andExpect(jsonPath("$.data[0].priceUSD").value(50))
                .andExpect(jsonPath("$.data[0].wageVND").doesNotExist())
                .andExpect(jsonPath("$.data[1].priceUSD").value(25))
                .andExpect(jsonPath("$.data[1].wageVND").value(250000));
        list(member, t.ws())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].priceUSD").doesNotExist())
                .andExpect(jsonPath("$.data[1].priceUSD").doesNotExist())
                .andExpect(jsonPath("$.data[1].wageVND").value(250000));
        list(newUser("pt_list_outsider", UserRole.USER), t.ws())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
    }

    @Test
    void createValidatesAndStopsAtFifteen() throws Exception {
        Tenant t = tenant("pt_create");
        User member = newUser("pt_create_member", UserRole.USER);
        join(member, t.ws(), WorkspaceRole.MEMBER);

        create(t.admin(), t.ws(), "{\"name\":\" Short \",\"priceUSD\":25,\"wageVND\":250000}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Short"))
                .andExpect(jsonPath("$.data.priceUSD").value(25))
                .andExpect(jsonPath("$.data.sortOrder").value(0))
                .andExpect(jsonPath("$.data.createdAt").exists());
        create(t.admin(), t.ws(), "{\"name\":\"VND only\",\"wageVND\":300000}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.priceUSD").doesNotExist())
                .andExpect(jsonPath("$.data.sortOrder").value(1));
        create(t.admin(), t.ws(), "{\"name\":\"empty\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
        create(t.admin(), t.ws(), "{\"name\":\"neg\",\"priceUSD\":-1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
        create(t.admin(), t.ws(), "{\"name\":\"\",\"priceUSD\":1}")
                .andExpect(status().isBadRequest());
        create(member, t.ws(), "{\"name\":\"m\",\"priceUSD\":1}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
        assertEquals(2, count(t.ws()));

        for (int i = 2; i < 15; i++) {
            seed(t.ws(), "t" + i, 1d, 1d, i);
        }
        create(t.admin(), t.ws(), "{\"name\":\"16th\",\"priceUSD\":1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICE_TEMPLATE_LIMIT_REACHED.getCode()));
        assertEquals(15, count(t.ws()));

        Integer audited = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM \"AuditLog\" WHERE action = 'price_template.created' AND \"targetType\" = 'PriceTemplate' "
                        + "AND \"workspaceId\" = ? AND \"actorUserId\" = ?", Integer.class, t.ws().getId(), t.admin().getId());
        assertEquals(2, audited);
    }

    @Test
    void twoConcurrentCreatesAtFourteenNeverReachSixteen() throws Exception {
        Tenant t = tenant("pt_race");
        for (int i = 0; i < 14; i++) {
            seed(t.ws(), "t" + i, 1d, 1d, i);
        }
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            String bearer = bearer(t.admin());
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String name = "race" + i;
                futures.add(pool.submit(() -> {
                    gate.await();
                    return mockMvc.perform(post("/api/v1/workspaces/" + t.ws().getId() + "/price-templates").with(csrf())
                                    .header("Authorization", bearer).contentType("application/json")
                                    .content("{\"name\":\"" + name + "\",\"priceUSD\":1}"))
                            .andReturn().getResponse().getStatus();
                }));
            }
            gate.countDown();
            List<Integer> statuses = List.of(futures.get(0).get(15, TimeUnit.SECONDS), futures.get(1).get(15, TimeUnit.SECONDS));
            assertTrue(statuses.contains(200), statuses.toString());
            assertTrue(statuses.contains(400), "lượt thứ hai phải nhận 1353: " + statuses);
        } finally {
            pool.shutdown();
        }
        assertEquals(15, count(t.ws()));
    }

    @Test
    void deleteIsScopedToThePathWorkspaceAndAudited() throws Exception {
        Tenant t = tenant("pt_delete");
        Tenant other = tenant("pt_delete_other");
        join(t.admin(), other.ws(), WorkspaceRole.ADMIN);
        String mine = seed(t.ws(), "mine", 1d, 1d, 0);
        String foreign = seed(other.ws(), "foreign", 1d, 1d, 0);

        String bogus = remove(t.admin(), t.ws(), UUID.randomUUID().toString())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICE_TEMPLATE_NOT_FOUND.getCode()))
                .andReturn().getResponse().getContentAsString();
        String crossed = remove(t.admin(), t.ws(), foreign)
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        assertEquals(bogus, crossed);
        assertEquals(1, count(other.ws()));

        remove(t.admin(), t.ws(), mine).andExpect(status().isOk());
        assertEquals(0, count(t.ws()));
        Integer audited = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM \"AuditLog\" WHERE action = 'price_template.deleted' AND \"targetId\" = ?", Integer.class, mine);
        assertEquals(1, audited);
    }

    @Test
    void writesFollowTheBillingGatesAndReadsSurviveGrace() throws Exception {
        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        try {
            Tenant locked = tenant("pt_locked");
            list(locked.admin(), locked.ws()).andExpect(jsonPath("$.code").value(ErrorCode.BILLING_LOCKED.getCode()));

            Tenant graced = tenant("pt_grace");
            seedSubscription(graced.profile(), PlanCode.AGENCY, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));
            list(graced.admin(), graced.ws()).andExpect(status().isOk());
            create(graced.admin(), graced.ws(), "{\"name\":\"g\",\"priceUSD\":1}")
                    .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_READ_ONLY.getCode()));
            assertEquals(0, count(graced.ws()));

            Tenant studio = tenant("pt_studio");
            seedSubscription(studio.profile(), PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
            Plan plan = planRepository.findById(PlanCode.STUDIO).orElseThrow();
            List<String> features = new ArrayList<>(plan.getFeatures());
            try {
                List<String> withoutVelox = new ArrayList<>(features);
                withoutVelox.remove("VELOX");
                plan.setFeatures(withoutVelox);
                planRepository.saveAndFlush(plan);
                create(studio.admin(), studio.ws(), "{\"name\":\"s\",\"priceUSD\":1}")
                        .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN.getCode()));
                list(studio.admin(), studio.ws()).andExpect(status().isOk());
            } finally {
                Plan restore = planRepository.findById(PlanCode.STUDIO).orElseThrow();
                restore.setFeatures(features);
                planRepository.saveAndFlush(restore);
            }
            create(studio.admin(), studio.ws(), "{\"name\":\"s\",\"priceUSD\":1}").andExpect(status().isOk());
        } finally {
            billingProperties.setEnforcementStart(original);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // fixtures
    // ---------------------------------------------------------------------------------------------------------------

    record Tenant(Profile profile, Workspace ws, User admin) {
    }

    private Tenant tenant(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser(tag + "_admin", UserRole.USER);
        join(admin, ws, WorkspaceRole.ADMIN);
        return new Tenant(profile, ws, admin);
    }

    private User newUser(String tag, UserRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(role).sessionVersion(0).emailVerified(true).build());
    }

    private void join(User user, Workspace ws, WorkspaceRole role) {
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build()));
    }

    private void seedSubscription(Profile profile, PlanCode plan, SubscriptionStatus status, LocalDateTime periodEnd) {
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profile.getId()).planCode(plan).status(status).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profile.getId()).addedAt(LocalDateTime.now()).build());
    }

    private String seed(Workspace ws, String name, Double usd, Double vnd, int sortOrder) {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO \"PriceTemplate\"(id, name, \"priceUSD\", \"wageVND\", \"sortOrder\", \"workspaceId\") "
                + "VALUES (?, ?, ?, ?, ?, ?)", id, name, usd, vnd, sortOrder, ws.getId());
        return id;
    }

    private int count(Workspace ws) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM \"PriceTemplate\" WHERE \"workspaceId\" = ?", Integer.class, ws.getId());
    }

    private ResultActions list(User caller, Workspace ws) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/price-templates").header("Authorization", bearer(caller)));
    }

    private ResultActions create(User caller, Workspace ws, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/price-templates").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json").content(body));
    }

    private ResultActions remove(User caller, Workspace ws, String templateId) throws Exception {
        return mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/price-templates/" + templateId).with(csrf())
                .header("Authorization", bearer(caller)));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
