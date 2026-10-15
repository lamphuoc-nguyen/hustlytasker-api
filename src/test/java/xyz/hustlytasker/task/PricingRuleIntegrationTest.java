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
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AF Giai đoạn G2 + G3 (OPEN_ITEMS N48 (4), D-AF-28…D-AF-33, Q-AF-3 = (c), Q-AF-9 = (b)) — bảng giá {@code PricingRule}.
 *
 * <p>Seed và kiểm DB bằng JDBC (không qua entity mới) để lớp này biên dịch được trên code CHƯA có G — đó là lượt đỏ: mọi route 404.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PricingRuleIntegrationTest {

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
    @Autowired ClientRepository clientRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanRepository planRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";
    private static final String FLAT = "{\"priceUSD\":25,\"wageVND\":250000}";
    private static final String PER_MINUTE = "{\"ratePerMinuteUSD\":15,\"wagePerMinuteVND\":100000,\"minimumUSD\":25,\"minimumVND\":250000}";
    private static final String DR_MARWAN = "{\"tiers\":["
            + "{\"maxSeconds\":60,\"priceUSD\":25,\"wageVND\":250000},"
            + "{\"maxSeconds\":120,\"priceUSD\":25,\"wageVND\":250000,\"extraPerBlock\":4,\"extraBlockSeconds\":10,\"extraWagePerBlock\":40000},"
            + "{\"maxSeconds\":300,\"priceUSD\":50,\"wageVND\":500000,\"extraPerBlock\":5,\"extraBlockSeconds\":10,\"extraWagePerBlock\":50000}]}";

    // ---------------------------------------------------------------------------------------------------------------
    // đọc
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void memberSeesOnlyVndKeysAdminSeesEverythingOutsiderIsRefused() throws Exception {
        Tenant t = tenant("pr_list");
        User member = newUser("pr_list_member", UserRole.USER);
        join(member, t.ws(), WorkspaceRole.MEMBER);
        seedRule(t.ws(), "tiered", null, "tiered_duration", DR_MARWAN, true, 5);
        seedRule(t.ws(), "flat", t.client().getId(), "flat", FLAT, false, 0);
        seedRule(t.ws(), "pm", null, "per_minute", PER_MINUTE, false, 1);

        // default trước, rồi sortOrder — bất kể thứ tự tạo
        list(t.admin(), t.ws())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].name").value("tiered"))
                .andExpect(jsonPath("$.data[0].isDefault").value(true))
                .andExpect(jsonPath("$.data[0].config.tiers[1].priceUSD").value(25))
                .andExpect(jsonPath("$.data[0].config.tiers[1].extraPerBlock").value(4))
                .andExpect(jsonPath("$.data[1].name").value("flat"))
                .andExpect(jsonPath("$.data[1].clientId").value(t.client().getId()))
                .andExpect(jsonPath("$.data[1].clientName").value(t.client().getName()))
                .andExpect(jsonPath("$.data[1].config.priceUSD").value(25))
                .andExpect(jsonPath("$.data[2].config.ratePerMinuteUSD").value(15))
                .andExpect(jsonPath("$.data[2].config.minimumUSD").value(25));

        // D-AF-31: whitelist VND — không khoá USD nào, kể cả trong tier
        list(member, t.ws())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].config.tiers[1].wageVND").value(250000))
                .andExpect(jsonPath("$.data[0].config.tiers[1].extraWagePerBlock").value(40000))
                .andExpect(jsonPath("$.data[0].config.tiers[1].extraBlockSeconds").value(10))
                .andExpect(jsonPath("$.data[0].config.tiers[1].priceUSD").doesNotExist())
                .andExpect(jsonPath("$.data[0].config.tiers[1].extraPerBlock").doesNotExist())
                .andExpect(jsonPath("$.data[1].config.wageVND").value(250000))
                .andExpect(jsonPath("$.data[1].config.priceUSD").doesNotExist())
                .andExpect(jsonPath("$.data[2].config.wagePerMinuteVND").value(100000))
                .andExpect(jsonPath("$.data[2].config.minimumVND").value(250000))
                .andExpect(jsonPath("$.data[2].config.ratePerMinuteUSD").doesNotExist())
                .andExpect(jsonPath("$.data[2].config.minimumUSD").doesNotExist());

        User outsider = newUser("pr_list_outsider", UserRole.USER);
        list(outsider, t.ws())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // tạo
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void createValidatesConfigPerRuleTypeAndGuardsTheClient() throws Exception {
        Tenant t = tenant("pr_create");
        User member = newUser("pr_create_member", UserRole.USER);
        join(member, t.ws(), WorkspaceRole.MEMBER);

        create(t.admin(), t.ws(), body("Flat", null, "flat", FLAT, null, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleType").value("flat"))
                .andExpect(jsonPath("$.data.isDefault").value(false))
                .andExpect(jsonPath("$.data.sortOrder").value(0))
                .andExpect(jsonPath("$.data.config.priceUSD").value(25))
                .andExpect(jsonPath("$.data.createdAt").exists());
        assertEquals(1, countRules(t.ws()));
        assertEquals("flat", jdbcTemplate.queryForObject("SELECT \"ruleType\" FROM \"PricingRule\" WHERE \"workspaceId\" = ?",
                String.class, t.ws().getId()));

        // config sai từng loại ⇒ 1350 kèm lý do
        expectConfigInvalid(t, body("x", null, "flat", "{\"wageVND\":1}", null, null), "priceUSD");
        expectConfigInvalid(t, body("x", null, "flat", "{\"priceUSD\":-1,\"wageVND\":1}", null, null), "≥ 0");
        expectConfigInvalid(t, body("x", null, "flat", "{\"priceUSD\":\"25\",\"wageVND\":1}", null, null), "priceUSD");
        expectConfigInvalid(t, body("x", null, "flat", "{\"priceUSD\":1,\"wageVND\":1,\"extra\":1}", null, null), "extra");
        expectConfigInvalid(t, body("x", null, "tiered_duration", "{\"tiers\":[]}", null, null), "tiers");
        expectConfigInvalid(t, body("x", null, "tiered_duration",
                "{\"tiers\":[{\"maxSeconds\":0,\"priceUSD\":1,\"wageVND\":1}]}", null, null), "maxSeconds");
        expectConfigInvalid(t, body("x", null, "tiered_duration",
                "{\"tiers\":[{\"maxSeconds\":1.5,\"priceUSD\":1,\"wageVND\":1}]}", null, null), "maxSeconds");
        expectConfigInvalid(t, body("x", null, "tiered_duration",
                "{\"tiers\":[{\"maxSeconds\":60,\"priceUSD\":1,\"wageVND\":1},{\"maxSeconds\":60,\"priceUSD\":2,\"wageVND\":2}]}",
                null, null), "trùng");
        expectConfigInvalid(t, body("x", null, "custom", "{\"formula\":\"1\",\"variables\":{}}", null, null), "custom");
        expectConfigInvalid(t, body("x", null, "weird", FLAT, null, null), "ruleType");

        // scalar config ⇒ Jackson từ chối ở tầng bind ⇒ 400 chung (không 500)
        create(t.admin(), t.ws(), "{\"name\":\"x\",\"ruleType\":\"flat\",\"config\":\"nope\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
        create(t.admin(), t.ws(), "{\"name\":\"\",\"ruleType\":\"flat\",\"config\":" + FLAT + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // client: profile khác / không ACTIVE ⇒ 1133; đúng ⇒ ok
        Client foreign = newClient(newProfile("pr_create_foreign"), "foreign", "ACTIVE");
        Client trashed = newClient(t.profile(), "trashed", "SOFT_DELETED");
        create(t.admin(), t.ws(), body("x", foreign.getId(), "flat", FLAT, null, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_CLIENT_INVALID.getCode()));
        create(t.admin(), t.ws(), body("x", trashed.getId(), "flat", FLAT, null, null))
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_CLIENT_INVALID.getCode()));
        create(t.admin(), t.ws(), body("Client rule", t.client().getId(), "per_minute", PER_MINUTE, true, 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clientName").value(t.client().getName()))
                .andExpect(jsonPath("$.data.isDefault").value(true))
                .andExpect(jsonPath("$.data.sortOrder").value(3));

        // MEMBER không ghi được
        create(member, t.ws(), body("x", null, "flat", FLAT, null, null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
        assertEquals(2, countRules(t.ws()));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // sửa
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void updateMergesProvidedKeysAndRequiresConfigWhenTheTypeChanges() throws Exception {
        Tenant t = tenant("pr_update");
        String ruleId = seedRule(t.ws(), "Old", null, "flat", FLAT, false, 0);

        // D-AF-30: đổi loại mà không gửi config ⇒ 1350
        update(t.admin(), t.ws(), ruleId, "{\"ruleType\":\"per_minute\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_RULE_CONFIG_INVALID.getCode()));
        // gửi kèm config đúng loại mới ⇒ ok
        update(t.admin(), t.ws(), ruleId, "{\"ruleType\":\"per_minute\",\"config\":" + PER_MINUTE + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleType").value("per_minute"))
                .andExpect(jsonPath("$.data.config.ratePerMinuteUSD").value(15));
        // config mới phải hợp loại HIỆN TẠI
        update(t.admin(), t.ws(), ruleId, "{\"config\":" + FLAT + "}")
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_RULE_CONFIG_INVALID.getCode()));
        // merge từng khoá: name trim, clientId, sortOrder; khoá vắng giữ nguyên
        update(t.admin(), t.ws(), ruleId, "{\"name\":\"  New  \",\"clientId\":" + t.client().getId() + ",\"sortOrder\":7}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("New"))
                .andExpect(jsonPath("$.data.clientId").value(t.client().getId()))
                .andExpect(jsonPath("$.data.sortOrder").value(7))
                .andExpect(jsonPath("$.data.ruleType").value("per_minute"));
        update(t.admin(), t.ws(), ruleId, "{\"clientId\":null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clientId").doesNotExist());
        update(t.admin(), t.ws(), ruleId, "{\"name\":\"   \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
        update(t.admin(), t.ws(), ruleId, "{}")
                .andExpect(status().isBadRequest());
        update(t.admin(), t.ws(), ruleId, "{\"isDefault\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isDefault").value(true));
        assertEquals(1, countDefaults(t.ws()));

        // G3-IDOR: rule của workspace khác qua đường workspace này ⇒ cùng 404 + cùng body như id bịa
        Tenant other = tenant("pr_update_other");
        join(t.admin(), other.ws(), WorkspaceRole.ADMIN);
        String foreignRule = seedRule(other.ws(), "Foreign", null, "flat", FLAT, false, 0);
        String bogus = update(t.admin(), t.ws(), UUID.randomUUID().toString(), "{\"name\":\"x\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_RULE_NOT_FOUND.getCode()))
                .andReturn().getResponse().getContentAsString();
        String crossed = update(t.admin(), t.ws(), foreignRule, "{\"name\":\"x\"}")
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        assertEquals(bogus, crossed);
        assertEquals("Foreign", jdbcTemplate.queryForObject("SELECT name FROM \"PricingRule\" WHERE id = ?", String.class, foreignRule));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // default
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void setDefaultMovesTheFlagAndConcurrentDefaultsLeaveExactlyOne() throws Exception {
        Tenant t = tenant("pr_default");
        String a = seedRule(t.ws(), "A", null, "flat", FLAT, true, 0);
        String b = seedRule(t.ws(), "B", null, "flat", FLAT, false, 1);

        setDefault(t.admin(), t.ws(), b)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isDefault").value(true));
        assertEquals(List.of(b), defaultIds(t.ws()));

        // D-AF-32: partial unique index V27 tồn tại thật
        Integer indexes = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM pg_indexes WHERE tablename = 'PricingRule' AND indexname = 'PricingRule_workspaceId_default_key'",
                Integer.class);
        assertEquals(1, indexes);

        // tạo-default + set-default song song ⇒ đúng một default; bên thua (nếu đua thật) nhận 409
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            String bearer = bearer(t.admin());
            Future<Integer> creating = pool.submit(() -> {
                gate.await();
                return mockMvc.perform(post("/api/v1/workspaces/" + t.ws().getId() + "/pricing-rules").with(csrf())
                                .header("Authorization", bearer).contentType("application/json")
                                .content(body("C", null, "flat", FLAT, true, 2)))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> switching = pool.submit(() -> {
                gate.await();
                return mockMvc.perform(post("/api/v1/workspaces/" + t.ws().getId() + "/pricing-rules/" + a + "/default").with(csrf())
                                .header("Authorization", bearer))
                        .andReturn().getResponse().getStatus();
            });
            gate.countDown();
            List<Integer> statuses = List.of(creating.get(15, TimeUnit.SECONDS), switching.get(15, TimeUnit.SECONDS));
            assertTrue(statuses.stream().allMatch(s -> s == 200 || s == 409), "chỉ 200 hoặc 409 (1351): " + statuses);
        } finally {
            pool.shutdown();
        }
        assertEquals(1, countDefaults(t.ws()), "đúng một default sau cuộc đua");
        assertTrue(countRules(t.ws()) >= 2);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // xoá + audit
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void deleteIsHardAndEveryWriteIsAudited() throws Exception {
        Tenant t = tenant("pr_delete");
        String created = create(t.admin(), t.ws(), body("Audited", null, "flat", FLAT, null, null))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String ruleId = jdbcTemplate.queryForObject("SELECT id FROM \"PricingRule\" WHERE \"workspaceId\" = ?", String.class, t.ws().getId());
        assertTrue(created.contains(ruleId));
        update(t.admin(), t.ws(), ruleId, "{\"name\":\"Renamed\"}").andExpect(status().isOk());
        setDefault(t.admin(), t.ws(), ruleId).andExpect(status().isOk());
        deleteRule(t.admin(), t.ws(), ruleId).andExpect(status().isOk());
        assertEquals(0, countRules(t.ws()));
        deleteRule(t.admin(), t.ws(), ruleId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_RULE_NOT_FOUND.getCode()));

        for (String action : List.of("pricing_rule.created", "pricing_rule.updated", "pricing_rule.set_default", "pricing_rule.deleted")) {
            Integer rows = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM \"AuditLog\" WHERE action = ? AND \"targetType\" = 'PricingRule' AND \"targetId\" = ? "
                            + "AND \"workspaceId\" = ? AND \"actorUserId\" = ?",
                    Integer.class, action, ruleId, t.ws().getId(), t.admin().getId());
            assertEquals(1, rows, action);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // quote (Q-AF-3 = (c))
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void quoteRunsTheEngineAndPicksTheRuleLikeTheLegacyScreen() throws Exception {
        Tenant t = tenant("pr_quote");
        User member = newUser("pr_quote_member", UserRole.USER);
        join(member, t.ws(), WorkspaceRole.MEMBER);
        String tiered = seedRule(t.ws(), "Dr. Marwan", null, "tiered_duration", DR_MARWAN, true, 0);
        seedRule(t.ws(), "Client flat", t.client().getId(), "flat", FLAT, false, 0);

        // không client ⇒ rule chung mặc định; 90s ⇒ 25 + 3 × 4 = 37$ / 370 000
        quote(t.admin(), t.ws(), "{\"durationSeconds\":90}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleId").value(tiered))
                .andExpect(jsonPath("$.data.ruleType").value("tiered_duration"))
                .andExpect(jsonPath("$.data.priceUSD").value(37.00))
                .andExpect(jsonPath("$.data.wageVND").value(370000))
                .andExpect(jsonPath("$.data.durationSeconds").value(90));
        // có client ⇒ rule của client thắng rule chung (dù rule chung là default)? Không: mặc định trước, rồi sortOrder —
        // rule chung default đứng trước rule client không default, đúng hệ cũ (relevantRules.find(isDefault) ?? relevantRules[0]).
        quote(t.admin(), t.ws(), "{\"clientId\":" + t.client().getId() + ",\"durationSeconds\":90}")
                .andExpect(jsonPath("$.data.ruleId").value(tiered));
        // chọn đích danh rule flat ⇒ bỏ qua độ dài
        String flatId = jdbcTemplate.queryForObject("SELECT id FROM \"PricingRule\" WHERE \"workspaceId\" = ? AND \"ruleType\" = 'flat'",
                String.class, t.ws().getId());
        quote(t.admin(), t.ws(), "{\"ruleId\":\"" + flatId + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.priceUSD").value(25.00))
                .andExpect(jsonPath("$.data.durationSeconds").doesNotExist());
        // độ dài 0/vắng với tiered ⇒ 1354
        quote(t.admin(), t.ws(), "{\"ruleId\":\"" + tiered + "\",\"durationSeconds\":0}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_QUOTE_DURATION_REQUIRED.getCode()));
        quote(t.admin(), t.ws(), "{}")
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_QUOTE_DURATION_REQUIRED.getCode()));
        quote(t.admin(), t.ws(), "{\"durationSeconds\":-1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
        // MEMBER: được tính nhưng không thấy USD
        quote(member, t.ws(), "{\"durationSeconds\":90}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wageVND").value(370000))
                .andExpect(jsonPath("$.data.priceUSD").doesNotExist());
        // rule của workspace khác ⇒ 1349
        Tenant other = tenant("pr_quote_other");
        String foreignRule = seedRule(other.ws(), "Foreign", null, "flat", FLAT, true, 0);
        quote(t.admin(), t.ws(), "{\"ruleId\":\"" + foreignRule + "\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_RULE_NOT_FOUND.getCode()));
        // workspace chưa có rule ⇒ data: null
        Workspace empty = newWorkspace(t.profile(), "pr_quote_empty", WorkspaceStatus.ACTIVE);
        join(t.admin(), empty, WorkspaceRole.ADMIN);
        quote(t.admin(), empty, "{\"durationSeconds\":90}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // gói (ô bảng rule × path F17)
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void writesFollowTheBillingGatesAndReadsSurviveGrace() throws Exception {
        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        try {
            // LOCKED (không gói) ⇒ đọc lẫn ghi 1271
            Tenant locked = tenant("pr_locked");
            list(locked.admin(), locked.ws()).andExpect(jsonPath("$.code").value(ErrorCode.BILLING_LOCKED.getCode()));
            create(locked.admin(), locked.ws(), body("x", null, "flat", FLAT, null, null))
                    .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_LOCKED.getCode()));

            // GRACE ⇒ đọc + quote qua, ghi 1270, không ghi gì
            Tenant graced = tenant("pr_grace");
            seedRule(graced.ws(), "g", null, "flat", FLAT, true, 0);
            seedSubscription(graced.profile(), PlanCode.AGENCY, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));
            list(graced.admin(), graced.ws()).andExpect(status().isOk());
            quote(graced.admin(), graced.ws(), "{}").andExpect(status().isOk()).andExpect(jsonPath("$.data.priceUSD").value(25.00));
            create(graced.admin(), graced.ws(), body("x", null, "flat", FLAT, null, null))
                    .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_READ_ONLY.getCode()));
            assertEquals(1, countRules(graced.ws()));

            // Gói thiếu VELOX (Q-AF-9 = (b)) ⇒ ghi + quote 1272, list vẫn đọc. Mọi gói seed có VELOX ⇒ sửa tạm STUDIO rồi trả lại.
            Tenant studio = tenant("pr_studio");
            seedRule(studio.ws(), "s", null, "flat", FLAT, true, 0);
            seedSubscription(studio.profile(), PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
            Plan plan = planRepository.findById(PlanCode.STUDIO).orElseThrow();
            List<String> features = new ArrayList<>(plan.getFeatures());
            try {
                List<String> withoutVelox = new ArrayList<>(features);
                withoutVelox.remove("VELOX");
                plan.setFeatures(withoutVelox);
                planRepository.saveAndFlush(plan);
                create(studio.admin(), studio.ws(), body("x", null, "flat", FLAT, null, null))
                        .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN.getCode()));
                quote(studio.admin(), studio.ws(), "{}")
                        .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN.getCode()));
                list(studio.admin(), studio.ws()).andExpect(status().isOk());
            } finally {
                Plan restore = planRepository.findById(PlanCode.STUDIO).orElseThrow();
                restore.setFeatures(features);
                planRepository.saveAndFlush(restore);
            }
            create(studio.admin(), studio.ws(), body("x", null, "flat", FLAT, null, null)).andExpect(status().isOk());
        } finally {
            billingProperties.setEnforcementStart(original);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // fixtures
    // ---------------------------------------------------------------------------------------------------------------

    record Tenant(Profile profile, Workspace ws, User admin, Client client) {
    }

    private Tenant tenant(String tag) {
        Profile profile = newProfile(tag);
        Workspace ws = newWorkspace(profile, tag + "_ws", WorkspaceStatus.ACTIVE);
        User admin = newUser(tag + "_admin", UserRole.USER);
        join(admin, ws, WorkspaceRole.ADMIN);
        return new Tenant(profile, ws, admin, newClient(profile, tag + "_client", "ACTIVE"));
    }

    private Profile newProfile(String tag) {
        return profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
    }

    private Workspace newWorkspace(Profile profile, String tag, WorkspaceStatus status) {
        return workspaceRepository.save(Workspace.builder().name(tag + "_" + UUID.randomUUID())
                .profileId(profile.getId()).status(status).build());
    }

    private User newUser(String tag, UserRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(role).sessionVersion(0).emailVerified(true).build());
    }

    private void join(User user, Workspace ws, WorkspaceRole role) {
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build()));
    }

    private Client newClient(Profile profile, String name, String status) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID().toString().substring(0, 4))
                .profileId(profile.getId()).status(status).updatedAt(LocalDateTime.now()).build());
    }

    private void seedSubscription(Profile profile, PlanCode plan, SubscriptionStatus status, LocalDateTime periodEnd) {
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profile.getId()).planCode(plan).status(status).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profile.getId()).addedAt(LocalDateTime.now()).build());
    }

    /** JDBC thẳng vào bảng V1 — không qua entity mới, để lớp này biên dịch trên code chưa có G (lượt đỏ). */
    private String seedRule(Workspace ws, String name, Integer clientId, String ruleType, String configJson, boolean isDefault,
                            int sortOrder) {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO \"PricingRule\"(id, name, \"clientId\", \"workspaceId\", \"profileId\", \"ruleType\", config, "
                        + "\"isDefault\", \"sortOrder\", \"updatedAt\") VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, now())",
                id, name, clientId, ws.getId(), ws.getProfileId(), ruleType, configJson, isDefault, sortOrder);
        return id;
    }

    private int countRules(Workspace ws) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM \"PricingRule\" WHERE \"workspaceId\" = ?", Integer.class, ws.getId());
    }

    private int countDefaults(Workspace ws) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM \"PricingRule\" WHERE \"workspaceId\" = ? AND \"isDefault\"",
                Integer.class, ws.getId());
    }

    private List<String> defaultIds(Workspace ws) {
        return jdbcTemplate.queryForList("SELECT id FROM \"PricingRule\" WHERE \"workspaceId\" = ? AND \"isDefault\"", String.class,
                ws.getId());
    }

    private static String body(String name, Integer clientId, String ruleType, String configJson, Boolean isDefault, Integer sortOrder) {
        StringBuilder sb = new StringBuilder("{\"name\":\"").append(name).append("\",\"ruleType\":\"").append(ruleType)
                .append("\",\"config\":").append(configJson);
        if (clientId != null) {
            sb.append(",\"clientId\":").append(clientId);
        }
        if (isDefault != null) {
            sb.append(",\"isDefault\":").append(isDefault);
        }
        if (sortOrder != null) {
            sb.append(",\"sortOrder\":").append(sortOrder);
        }
        return sb.append('}').toString();
    }

    private void expectConfigInvalid(Tenant t, String body, String reasonFragment) throws Exception {
        String message = create(t.admin(), t.ws(), body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PRICING_RULE_CONFIG_INVALID.getCode()))
                .andReturn().getResponse().getContentAsString();
        assertTrue(message.contains(reasonFragment), "lý do phải chỉ tới khoá sai — thiếu '" + reasonFragment + "' trong: " + message);
    }

    private ResultActions list(User caller, Workspace ws) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/pricing-rules").header("Authorization", bearer(caller)));
    }

    private ResultActions create(User caller, Workspace ws, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/pricing-rules").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json").content(body));
    }

    private ResultActions update(User caller, Workspace ws, String ruleId, String body) throws Exception {
        return mockMvc.perform(patch("/api/v1/workspaces/" + ws.getId() + "/pricing-rules/" + ruleId).with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json").content(body));
    }

    private ResultActions deleteRule(User caller, Workspace ws, String ruleId) throws Exception {
        return mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/pricing-rules/" + ruleId).with(csrf())
                .header("Authorization", bearer(caller)));
    }

    private ResultActions setDefault(User caller, Workspace ws, String ruleId) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/pricing-rules/" + ruleId + "/default").with(csrf())
                .header("Authorization", bearer(caller)));
    }

    private ResultActions quote(User caller, Workspace ws, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/pricing-rules/quote").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json").content(body));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
