package xyz.hustlytasker.billing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.GatewayTransaction;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanRedemptionCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionEvent;
import xyz.hustlytasker.billing.entity.SubscriptionEventSource;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.gateway.GatewayPrice;
import java.math.BigDecimal;
import xyz.hustlytasker.billing.gateway.FakePaymentGateway;
import xyz.hustlytasker.billing.gateway.GatewaySubscriptionSnapshot;
import xyz.hustlytasker.billing.gateway.WebhookSignatureVerifier;
import xyz.hustlytasker.billing.repository.GatewayTransactionRepository;
import xyz.hustlytasker.billing.repository.PlanCodeRedemptionRepository;
import xyz.hustlytasker.billing.repository.PlanRedemptionCodeRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.repository.SubscriptionEventRepository;
import xyz.hustlytasker.billing.scheduler.BillingJanitor;
import xyz.hustlytasker.billing.service.EntitlementStatus;
import xyz.hustlytasker.billing.service.Entitlements;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F17 Giai đoạn F — vòng đời thuê bao đi qua HTTP thật + webhook thật (chữ ký HMAC của {@link FakePaymentGateway},
 * cùng định dạng {@code Paddle-Signature}) + listener bất đồng bộ + cron (b) của {@link BillingJanitor}.
 *
 * <p>Mỗi test dựng user/profile riêng (rate limit checkout 10/giờ theo user; UNIQUE ownerProfileId). Công tắc tổng
 * {@code app.billing.enforcement-start} được bật/tắt qua setter của {@link BillingProperties} và trả về trạng thái ban
 * đầu ở {@link #restoreEnforcement()} — context được share giữa các test.
 */
class BillingLifecycleIntegrationTest extends AbstractIntegrationTest {

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JwtUtil jwtUtil;
    @Autowired BillingProperties properties;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired FakePaymentGateway fakeGateway;
    @Autowired BillingJanitor janitor;
    @Autowired xyz.hustlytasker.billing.repository.PlanRepository planRepository;
    @Autowired EntitlementsService entitlementsService;
    @Autowired QuotaService quotaService;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository memberRepository;
    @Autowired SubscriptionEventRepository eventRepository;
    @Autowired GatewayTransactionRepository transactionRepository;
    @Autowired PlanRedemptionCodeRepository codeRepository;
    @Autowired PlanCodeRedemptionRepository redemptionRepository;
    @Autowired WebhookEventRepository webhookEventRepository;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private String originalEnforcement;

    @BeforeEach
    void rememberEnforcement() {
        originalEnforcement = properties.getEnforcementStart();
        properties.setEnforcementStart(ENFORCED_SINCE);
    }

    @AfterEach
    void restoreEnforcement() {
        properties.setEnforcementStart(originalEnforcement);
    }

    // =====================================================================================================
    // checkout → webhook → ACTIVE
    // =====================================================================================================

    @Test
    void checkoutThenCompletedTransactionWebhookActivatesTheSubscription() throws Exception {
        Owner o = owner("lc_checkout");

        MvcResult checkout = mockMvc.perform(post(base(o) + "/checkout").with(csrf())
                        .header("Authorization", o.bearer).contentType("application/json")
                        .content(json(Map.of("planCode", "AGENCY", "billingInterval", "MONTH", "extraSeats", 2))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.checkoutUrl").value(org.hamcrest.Matchers.startsWith("fake://checkout/")))
                .andReturn();
        String subId = objectMapper.readTree(checkout.getResponse().getContentAsString()).path("data").path("subscriptionId").asString();

        PlanSubscription pending = subscriptionRepository.findById(subId).orElseThrow();
        assertEquals(SubscriptionStatus.PENDING, pending.getStatus(), "§3.4: redirect quay về không được tin — chỉ webhook đổi trạng thái");
        assertEquals(2, pending.getPurchasedSeats());
        assertEquals(EntitlementStatus.LOCKED, entitlementsService.getEntitlements(o.profile.getId()).status(),
                "PENDING chưa từng kích hoạt = LOCKED, không phải GRACE");

        String eventId = "evt_" + UUID.randomUUID();
        String body = transactionEvent(eventId, "transaction.completed", "txn_1_" + eventId, "sub_pd_" + subId,
                subId, "AGENCY", "2490000", LocalDateTime.now().plusDays(30));
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.processed").value(true));

        awaitUntil("thuê bao " + subId + " ACTIVE", () -> statusOf(subId) == SubscriptionStatus.ACTIVE);
        PlanSubscription active = subscriptionRepository.findById(subId).orElseThrow();
        assertEquals("sub_pd_" + subId, active.getPaddleSubscriptionId());
        assertEquals("ctm_test", active.getPaddleCustomerId());
        assertNotNull(active.getCurrentPeriodEnd());
        assertNull(active.getGraceEndsAt());
        assertNotNull(webhookEventRepository.findById(eventId).orElseThrow().getProcessedAt(), "CAS markProcessed đã chạy");

        GatewayTransaction txn = transactionRepository.findByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, "txn_1_" + eventId).orElseThrow();
        assertEquals(subId, txn.getSubscriptionId());
        assertEquals(o.profile.getId(), txn.getProfileId());
        assertEquals(0, txn.getAmount().compareTo(new java.math.BigDecimal("2490000")), "D7: VND hệ số 1, không ×100");
        assertEquals(GatewayTransaction.STATUS_COMPLETED, txn.getStatus());
        assertNotNull(txn.getMatchedAt());

        List<SubscriptionEvent> events = eventRepository.findBySubscriptionIdOrderByOccurredAtDesc(subId, org.springframework.data.domain.PageRequest.of(0, 10));
        SubscriptionEvent completed = events.stream().filter(e -> "payment_completed".equals(e.getType())).findFirst().orElseThrow();
        assertEquals(SubscriptionEventSource.WEBHOOK, completed.getSource());
        assertEquals(SubscriptionStatus.PENDING, completed.getFromStatus());
        assertEquals(SubscriptionStatus.ACTIVE, completed.getToStatus());
        assertEquals(eventId, completed.getWebhookEventId());

        mockMvc.perform(get(base(o) + "/entitlements").header("Authorization", o.bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.planCode").value("AGENCY"))
                .andExpect(jsonPath("$.data.isOwner").value(true))
                .andExpect(jsonPath("$.data.readOnly").value(false))
                .andExpect(jsonPath("$.data.enforced").value(true))
                .andExpect(jsonPath("$.data.seatLimit").value(17))
                .andExpect(jsonPath("$.data.features").value(org.hamcrest.Matchers.hasItem("FINANCE_SUITE")));
        mockMvc.perform(get(base(o) + "/portal-url").header("Authorization", o.bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value("fake://portal/ctm_test"));
    }

    @Test
    void theSameWebhookDeliveredTwiceIsAckedButAppliedExactlyOnce() throws Exception {
        Owner o = owner("lc_dup");
        String subId = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.PENDING, null).getId();
        String eventId = "evt_" + UUID.randomUUID();
        String body = transactionEvent(eventId, "transaction.completed", "txn_dup_" + eventId, "sub_pd_" + subId,
                subId, "STUDIO", "990000", LocalDateTime.now().plusDays(30));
        String signature = fakeGateway.sign(body);

        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, signature))
                .andExpect(status().isOk()).andExpect(jsonPath("$.processed").value(true));
        // Paddle retry cùng event_id (cùng chữ ký cũng hợp lệ — ts vẫn trong cửa sổ).
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, signature))
                .andExpect(status().isOk()).andExpect(jsonPath("$.processed").value(false));

        awaitUntil("ACTIVE", () -> statusOf(subId) == SubscriptionStatus.ACTIVE);
        settle();
        long completed = eventRepository.findBySubscriptionIdOrderByOccurredAtDesc(subId, org.springframework.data.domain.PageRequest.of(0, 20))
                .stream().filter(e -> "payment_completed".equals(e.getType())).count();
        assertEquals(1, completed, "idempotency: một sự kiện, một dòng sổ, một lần chuyển trạng thái");
        assertEquals(1, transactionRepository.findByProfileIdOrderByOccurredAtDesc(o.profile.getId(), org.springframework.data.domain.PageRequest.of(0, 10)).size());
    }

    @Test
    void aWebhookWithABrokenSignatureIsRejectedWithoutTouchingTheLedger() throws Exception {
        String eventId = "evt_" + UUID.randomUUID();
        String body = transactionEvent(eventId, "transaction.completed", "txn_bad", "sub_none", UUID.randomUUID().toString(),
                "STUDIO", "1", LocalDateTime.now().plusDays(1));
        String good = fakeGateway.sign(body);

        // (1) không có header
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.reason").value("invalid_signature"));
        // (2) HMAC sai
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, good.replaceAll("h1=.*", "h1=" + "0".repeat(64))))
                .andExpect(status().isUnauthorized());
        // (3) body bị sửa sau khi ký
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body.replace("\"1\"", "\"999999999\"")).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, good))
                .andExpect(status().isUnauthorized());
        // (4) timestamp ngoài cửa sổ chống replay
        long stale = LocalDateTime.now().toEpochSecond(ZoneOffset.UTC) - properties.getPaddle().getWebhookToleranceSeconds() - 60;
        String staleSig = new WebhookSignatureVerifier(FakePaymentGateway.WEBHOOK_SECRET, 300, java.time.Clock.systemUTC()).sign(body, stale);
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, staleSig))
                .andExpect(status().isUnauthorized());
        // (5) POST rỗng ⇒ 401, không phải 500
        mockMvc.perform(post("/api/v1/webhooks/paddle").header(WebhookSignatureVerifier.HEADER, good))
                .andExpect(status().isUnauthorized());

        assertTrue(webhookEventRepository.findById(eventId).isEmpty(), "chữ ký sai ⇒ từ chối, KHÔNG ghi sổ");
        assertTrue(transactionRepository.findByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, "txn_bad").isEmpty());
    }

    @Test
    void aWebhookWithoutAnEventIdIsA400NotALedgerRow() throws Exception {
        String body = "{\"event_type\":\"transaction.completed\",\"data\":{\"id\":\"txn_x\"}}";
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void afterADowngradeTheCustomerKeepsTheOldPlansRightsUntilTheCronCutsThemAtPeriodEnd() {
        // H24 (chốt 2026-09-10, hybrid). Paddle KHÔNG hoãn được đổi gói — items xuống STUDIO ngay. Nhưng khách
        // đã trả tiền trọn kỳ AGENCY, nên QUYỀN giữ ở AGENCY tới hết kỳ. Ba thứ phải đúng cùng lúc:
        //   1. planCode = STUDIO  (khớp cổng ⇒ đối soát (c) không WARN giả)
        //   2. quota vẫn nới theo AGENCY tới mốc
        //   3. cron cắt đúng mốc, KHÔNG chờ webhook (sẽ chẳng có webhook nào cho mốc này cả)
        Owner o = owner("lc_h24");
        LocalDateTime periodEnd = LocalDateTime.now().plusDays(12);
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, periodEnd);
        s.setRetainedPlanCode(PlanCode.AGENCY);
        s.setEffectivePlanFrom(periodEnd);
        subscriptionRepository.save(s);

        Entitlements during = entitlementsService.getEntitlements(o.profile.getId());
        assertEquals(PlanCode.AGENCY, during.planCode(),
                "còn hạn giữ quyền ⇒ quyền tính theo AGENCY dù planCode trong DB đã là STUDIO");
        assertEquals(PlanCode.STUDIO, subscriptionRepository.findById(s.getId()).orElseThrow().getPlanCode(),
                "planCode vẫn phải bằng gói bên cổng — giữ quyền là quyền CỘNG THÊM, không phải nguồn sự thật thứ hai");

        // Cron chạy TRƯỚC mốc: chưa được cắt.
        janitor.expireByTime(LocalDateTime.now().plusDays(11));
        assertEquals(PlanCode.AGENCY, subscriptionRepository.findById(s.getId()).orElseThrow().getRetainedPlanCode());

        // Cron chạy SAU mốc: cắt, và từ đó quota tụt về STUDIO.
        janitor.expireByTime(periodEnd.plusMinutes(1));
        PlanSubscription after = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertNull(after.getRetainedPlanCode(), "cron phải cắt đúng mốc, không chờ webhook");
        assertNull(after.getEffectivePlanFrom());
        assertEquals(PlanCode.STUDIO, entitlementsService.getEntitlements(o.profile.getId()).planCode(),
                "hết hạn giữ quyền ⇒ quyền tụt về gói thật");
    }

    @Test
    void aPlanChangeIsReadFromItemPriceIdsNotFromStaleCustomData() throws Exception {
        // ĐO ĐƯỢC TRÊN SANDBOX THẬT 2026-09-10, và đây là lỗi mà 16 test stub của C2 KHÔNG THỂ bắt:
        // custom_data ghi MỘT LẦN lúc checkout, changePlan chỉ PATCH items ⇒ Paddle không bao giờ cập nhật
        // custom_data. Sau khi nâng STUDIO→AGENCY, chính webhook subscription.updated của lượt nâng đó mang
        // custom_data.planCode = STUDIO kèm items = giá AGENCY. Bản cũ đọc custom_data ⇒ ghi đè ngược gói về
        // STUDIO vài giây sau khi khách nâng: khách trả tiền AGENCY, quota chặn theo STUDIO.
        // Stub không bắt được vì stub tự dựng custom_data nên hai bên luôn khớp — chỉ payload THẬT mới lệch.
        User admin = newUser("lc_items_admin", UserRole.ADMIN);
        wirePlan(admin, PlanCode.STUDIO, "pri_it_studio_m", "pri_it_studio_y", "pri_it_seat_s_m", "pri_it_seat_s_y");
        // SCALE chứ không phải AGENCY: bảng Plan dùng CHUNG giữa các test, và một test khác ghim
        // "AGENCY chưa nối giá" để chứng minh lượt lưu hỏng không để lại nửa cấu hình nào.
        wirePlan(admin, PlanCode.SCALE, "pri_it_scale_m", "pri_it_scale_y", "pri_it_seat_sc_m", "pri_it_seat_sc_y");

        Owner o = owner("lc_items");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE,
                LocalDateTime.now().plusDays(20));
        s.setPaddleSubscriptionId("sub_items_" + s.getId());
        s.setPurchasedSeats(0);
        subscriptionRepository.save(s);

        // custom_data nói STUDIO (giá trị cũ, đóng băng từ lúc checkout) — items nói AGENCY + 3 ghế.
        String eventId = "evt_" + UUID.randomUUID();
        String body = subscriptionEvent(eventId, "subscription.updated", s.getPaddleSubscriptionId(), s.getId(),
                "active", "STUDIO", LocalDateTime.now().plusDays(20),
                "pri_it_scale_m:1", "pri_it_seat_sc_m:3");
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());

        awaitUntil("gói đọc theo id giá, không theo custom_data",
                () -> subscriptionRepository.findById(s.getId()).orElseThrow().getPlanCode() == PlanCode.SCALE);
        PlanSubscription after = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertEquals(PlanCode.SCALE, after.getPlanCode(), "items thắng custom_data");
        assertEquals(3, after.getPurchasedSeats(), "số ghế lấy từ quantity của dòng giá ghế");
    }

    /** Nối một gói với 4 id giá qua endpoint admin — FakePaymentGateway trả giá cho id bất kỳ. */
    private void wirePlan(User admin, PlanCode code, String m, String y, String sm, String sy) throws Exception {
        fakeGateway.putPrice(new GatewayPrice(m, new BigDecimal("10.00"), "USD", BillingInterval.MONTH));
        fakeGateway.putPrice(new GatewayPrice(y, new BigDecimal("120.00"), "USD", BillingInterval.YEAR));
        fakeGateway.putPrice(new GatewayPrice(sm, new BigDecimal("2.00"), "USD", BillingInterval.MONTH));
        fakeGateway.putPrice(new GatewayPrice(sy, new BigDecimal("24.00"), "USD", BillingInterval.YEAR));
        mockMvc.perform(put("/api/v1/admin/billing/plans/" + code + "/prices").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("monthPriceId", m, "yearPriceId", y,
                                "seatMonthPriceId", sm, "seatYearPriceId", sy))))
                .andExpect(status().isOk());
    }

    // ---- cấu hình giá: admin trỏ price id, HỆ THỐNG đọc số tiền về (chốt 2026-09-10) ---------------------

    @Test
    void adminWiresAPlanToTheCatalogAndTheAmountsComeBackFromTheGatewayNotFromTheRequest() throws Exception {
        User admin = newUser("lc_price_admin", UserRole.ADMIN);
        fakeGateway.putPrice(new GatewayPrice("pri_x_month", new BigDecimal("35.00"), "USD", BillingInterval.MONTH));
        fakeGateway.putPrice(new GatewayPrice("pri_x_year", new BigDecimal("348.00"), "USD", BillingInterval.YEAR));
        fakeGateway.putPrice(new GatewayPrice("pri_x_seat_m", new BigDecimal("6.00"), "USD", BillingInterval.MONTH));
        fakeGateway.putPrice(new GatewayPrice("pri_x_seat_y", new BigDecimal("72.00"), "USD", BillingInterval.YEAR));

        mockMvc.perform(put("/api/v1/admin/billing/plans/STUDIO/prices").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("monthPriceId", "pri_x_month", "yearPriceId", "pri_x_year",
                                "seatMonthPriceId", "pri_x_seat_m", "seatYearPriceId", "pri_x_seat_y"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configured").value(true))
                .andExpect(jsonPath("$.data.monthPriceId").value("pri_x_month"))
                // Số tiền KHÔNG có trong request — nó tới từ cổng. $348/năm ⇒ hiển thị $29/tháng.
                .andExpect(jsonPath("$.data.monthlyUsd").value(35.00))
                .andExpect(jsonPath("$.data.annualMonthlyUsd").value(29.00))
                .andExpect(jsonPath("$.data.extraSeatUsd").value(6.00))
                .andExpect(jsonPath("$.data.priceSyncedAt").isNotEmpty());

        // Và bảng giá công khai đi theo, không cần ai gõ lại số.
        mockMvc.perform(get("/api/v1/billing/plans").header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.code == 'STUDIO')].monthlyUsd").value(org.hamcrest.Matchers.hasItem(35.00)));
    }

    @Test
    void aPriceIdWithTheWrongBillingCycleIsRejectedAndNothingIsSaved() throws Exception {
        User admin = newUser("lc_price_mismatch", UserRole.ADMIN);
        // Id có thật, nhưng là giá NĂM và đang bị gán vào ô "tháng" — bán gói năm với giá tháng.
        fakeGateway.putPrice(new GatewayPrice("pri_y_year", new BigDecimal("1188.00"), "USD", BillingInterval.YEAR));
        fakeGateway.putPrice(new GatewayPrice("pri_y_seat_m", new BigDecimal("5.00"), "USD", BillingInterval.MONTH));
        fakeGateway.putPrice(new GatewayPrice("pri_y_seat_y", new BigDecimal("60.00"), "USD", BillingInterval.YEAR));

        mockMvc.perform(put("/api/v1/admin/billing/plans/AGENCY/prices").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("monthPriceId", "pri_y_year", "yearPriceId", "pri_y_year",
                                "seatMonthPriceId", "pri_y_seat_m", "seatYearPriceId", "pri_y_seat_y"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_PRICE_INTERVAL_MISMATCH.getCode()));

        // Hỏng một id ⇒ KHÔNG lưu một phần: gói vẫn chưa nối, không có nửa cấu hình nào sót lại.
        mockMvc.perform(get("/api/v1/admin/billing/plans").header("Authorization", bearer(admin)))
                .andExpect(jsonPath("$.data[?(@.code == 'AGENCY')].monthPriceId")
                        .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.nullValue())));
    }

    @Test
    void configuringPricesIsAdminOnlyAndUnknownIdsAreRefused() throws Exception {
        Owner notAdmin = owner("lc_price_notadmin");
        mockMvc.perform(put("/api/v1/admin/billing/plans/SCALE/prices").with(csrf())
                        .header("Authorization", bearer(notAdmin.user)).contentType("application/json")
                        .content(json(Map.of("monthPriceId", "a", "yearPriceId", "b",
                                "seatMonthPriceId", "c", "seatYearPriceId", "d"))))
                .andExpect(status().isForbidden());

        User admin = newUser("lc_price_unknown", UserRole.ADMIN);
        mockMvc.perform(put("/api/v1/admin/billing/plans/SCALE/prices").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("monthPriceId", "", "yearPriceId", "b",
                                "seatMonthPriceId", "c", "seatYearPriceId", "d"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aCompletedTransactionForAnUnknownSubscriptionIsRecordedAsUnmatchedForAdmins() throws Exception {
        String eventId = "evt_" + UUID.randomUUID();
        String txnId = "txn_orphan_" + eventId;
        String body = transactionEvent(eventId, "transaction.completed", txnId, "sub_unknown", UUID.randomUUID().toString(),
                null, "500000", LocalDateTime.now().plusDays(30));
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
        awaitUntil("giao dịch mồ côi ghi sổ", () -> transactionRepository.existsByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, txnId));
        awaitUntil("webhook đóng dấu", () -> webhookEventRepository.findById(eventId).orElseThrow().getProcessedAt() != null);

        GatewayTransaction orphan = transactionRepository.findByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, txnId).orElseThrow();
        assertNull(orphan.getSubscriptionId(), "tiền vào mà không khớp thuê bao ⇒ vẫn ghi sổ, chờ đối chiếu tay");
        assertNull(orphan.getMatchedAt());

        User admin = newUser("lc_admin_unmatched", UserRole.ADMIN);
        mockMvc.perform(get("/api/v1/admin/billing/transactions/unmatched").header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.providerTransactionId == '" + txnId + "')]").exists());
    }

    @Test
    void aFailedPaymentMovesToPastDueButKeepsRightsUntilPeriodEnd() throws Exception {
        Owner o = owner("lc_pastdue");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(10));
        s.setPaddleSubscriptionId("sub_pd_" + s.getId());
        subscriptionRepository.save(s);

        String eventId = "evt_" + UUID.randomUUID();
        String body = transactionEvent(eventId, "transaction.payment_failed", "txn_fail_" + eventId, s.getPaddleSubscriptionId(),
                null, null, "990000", null);
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
        awaitUntil("PAST_DUE", () -> statusOf(s.getId()) == SubscriptionStatus.PAST_DUE);

        Entitlements e = entitlementsService.getEntitlements(o.profile.getId());
        assertEquals(EntitlementStatus.ACTIVE, e.status(), "D9: Paddle đang retry — chỉ thông báo, không khoá");
        assertFalse(e.writeBlocked());
        assertEquals(GatewayTransaction.STATUS_FAILED, transactionRepository
                .findByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, "txn_fail_" + eventId).orElseThrow().getStatus());
        assertTrue(eventRepository.existsBySubscriptionIdAndType(s.getId(), "payment_failed"));
    }

    // =====================================================================================================
    // hết hạn (cron b) + GRACE → LOCKED
    // =====================================================================================================

    /**
     * AF A1.7 (OPEN_ITEMS N43 (4), Q-AF-5 = (a) chốt 2026-09-13): trial "một lần" tính theo NGƯỜI bấm (user OWNER), không
     * theo profile — trước bản vá tạo profile mới là có 14 ngày mới. Người khác vẫn được thử trên profile của họ.
     */
    @Test
    void aUserGetsExactlyOneTrialAcrossEveryProfileTheyOwn() throws Exception {
        Owner o = owner("lc_trial_once");
        mockMvc.perform(post(base(o) + "/trial").with(csrf()).header("Authorization", o.bearer).contentType("application/json")
                        .content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH"))))
                .andExpect(status().isOk());

        Profile second = newProfile();
        grant(o.user, second, ProfileRole.OWNER);
        mockMvc.perform(post("/api/v1/profiles/" + second.getId() + "/billing/trial").with(csrf())
                        .header("Authorization", o.bearer).contentType("application/json")
                        .content(json(Map.of("planCode", "AGENCY", "billingInterval", "MONTH"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1340));
        assertTrue(subscriptionRepository.findByOwnerProfileId(second.getId()).isEmpty(), "không có thuê bao nào được tạo nửa chừng");

        Owner other = owner("lc_trial_other");
        mockMvc.perform(post(base(other) + "/trial").with(csrf()).header("Authorization", other.bearer).contentType("application/json")
                        .content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH"))))
                .andExpect(status().isOk());
    }

    @Test
    void trialExpiryGoesToExpiredWithGraceThenReadOnlyThenLocked() throws Exception {
        Owner o = owner("lc_trial");
        MvcResult trial = mockMvc.perform(post(base(o) + "/trial").with(csrf())
                        .header("Authorization", o.bearer).contentType("application/json")
                        .content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("TRIALING"))
                .andReturn();
        String subId = objectMapper.readTree(trial.getResponse().getContentAsString()).path("data").path("id").asString();
        PlanSubscription s = subscriptionRepository.findById(subId).orElseThrow();
        assertEquals(LocalDateTime.now().plusDays(14).truncatedTo(ChronoUnit.HOURS), s.getTrialEndsAt().truncatedTo(ChronoUnit.HOURS), "D12: 14 ngày");
        assertEquals(100_000_000_000L, entitlementsService.getEntitlements(o.profile.getId()).storageLimitBytes(), "D3.2: trần 100 GB khi TRIALING");
        // Bắt đầu thử lần hai ⇒ 1269.
        mockMvc.perform(post(base(o) + "/trial").with(csrf()).header("Authorization", o.bearer).contentType("application/json")
                        .content(json(Map.of("planCode", "AGENCY", "billingInterval", "MONTH"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1269));

        // Hết thử — cron chưa chạy: dẫn xuất đã là GRACE (chỉ-đọc), cột thô vẫn TRIALING.
        LocalDateTime trialEnd = LocalDateTime.now().minusHours(2);
        s.setTrialEndsAt(trialEnd);
        subscriptionRepository.save(s);
        assertEquals(EntitlementStatus.GRACE, entitlementsService.getEntitlements(o.profile.getId()).status());
        AppException readOnly = assertThrows(AppException.class, () -> entitlementsService.assertWriteAllowed(o.profile.getId()));
        assertEquals(ErrorCode.BILLING_READ_ONLY, readOnly.getErrorCode());
        assertTrue(entitlementsService.getEntitlements(o.profile.getId()).hasFeature("VELOX"), "GRACE vẫn thấy tính năng gói cũ");

        janitor.expireByTime(LocalDateTime.now());
        PlanSubscription expired = subscriptionRepository.findById(subId).orElseThrow();
        assertEquals(SubscriptionStatus.EXPIRED, expired.getStatus());
        assertEquals(trialEnd.plusDays(properties.getGraceDays()).truncatedTo(ChronoUnit.SECONDS), expired.getGraceEndsAt().truncatedTo(ChronoUnit.SECONDS));
        assertTrue(eventRepository.existsBySubscriptionIdAndType(subId, "trial_expired"));
        // Chạy lại cron ⇒ không chuyển hai lần.
        janitor.expireByTime(LocalDateTime.now());
        assertEquals(1, eventRepository.findBySubscriptionIdOrderByOccurredAtDesc(subId, org.springframework.data.domain.PageRequest.of(0, 20))
                .stream().filter(e -> "trial_expired".equals(e.getType())).count());

        // Qua GRACE ⇒ LOCKED, không tính năng.
        expired.setGraceEndsAt(LocalDateTime.now().minusMinutes(1));
        subscriptionRepository.save(expired);
        Entitlements locked = entitlementsService.getEntitlements(o.profile.getId());
        assertEquals(EntitlementStatus.LOCKED, locked.status());
        assertTrue(locked.features().isEmpty());
        assertEquals(ErrorCode.BILLING_LOCKED, assertThrows(AppException.class,
                () -> entitlementsService.assertWriteAllowed(o.profile.getId())).getErrorCode());
        assertEquals(ErrorCode.BILLING_LOCKED, assertThrows(AppException.class,
                () -> entitlementsService.requireFeature(o.profile.getId(), "VELOX")).getErrorCode());
        mockMvc.perform(get(base(o) + "/entitlements").header("Authorization", o.bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("LOCKED"))
                .andExpect(jsonPath("$.data.readOnly").value(true));
    }

    @Test
    void trialEndingReminderIsSentOnceThreeDaysBefore() throws Exception {
        Owner o = owner("lc_trial_reminder");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.TRIALING, null);
        s.setTrialEndsAt(LocalDateTime.now().plusDays(2));
        subscriptionRepository.save(s);
        janitor.expireByTime(LocalDateTime.now());
        janitor.expireByTime(LocalDateTime.now());
        assertEquals(SubscriptionStatus.TRIALING, statusOf(s.getId()), "chưa hết thử thì không EXPIRED");
        assertEquals(1, eventRepository.findBySubscriptionIdOrderByOccurredAtDesc(s.getId(), org.springframework.data.domain.PageRequest.of(0, 20))
                .stream().filter(e -> "trial_ending_notified".equals(e.getType())).count(), "D9: nhắc đúng một lần");
    }

    @Test
    void cancelingAnInternalSubscriptionEndsAtPeriodEndAndTheCronExpiresIt() throws Exception {
        Owner o = owner("lc_cancel");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.TRIALING, null);
        s.setTrialEndsAt(LocalDateTime.now().plusDays(3));
        subscriptionRepository.save(s);

        mockMvc.perform(post(base(o) + "/cancel").with(csrf()).header("Authorization", o.bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELED"));
        PlanSubscription canceled = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertEquals(s.getTrialEndsAt().truncatedTo(ChronoUnit.SECONDS), canceled.getCurrentPeriodEnd().truncatedTo(ChronoUnit.SECONDS),
                "huỷ nội bộ: hiệu lực tới hết mốc thử");
        assertEquals(EntitlementStatus.ACTIVE, entitlementsService.getEntitlements(o.profile.getId()).status(), "D9: dùng nốt kỳ");

        janitor.expireByTime(LocalDateTime.now());
        assertEquals(SubscriptionStatus.CANCELED, statusOf(s.getId()), "chưa tới cuối kỳ");
        janitor.expireByTime(LocalDateTime.now().plusDays(4));
        assertEquals(SubscriptionStatus.EXPIRED, statusOf(s.getId()));
        assertTrue(eventRepository.existsBySubscriptionIdAndType(s.getId(), "period_ended"));
    }

    @Test
    void anUnprocessedWebhookIsRedeliveredByTheJanitorAndOnlyForThisProvider() throws Exception {
        Owner o = owner("lc_reenqueue");
        String subId = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.PENDING, null).getId();
        String eventId = "evt_" + UUID.randomUUID();
        String body = transactionEvent(eventId, "transaction.completed", "txn_re_" + eventId, "sub_pd_" + subId,
                subId, "STUDIO", "990000", LocalDateTime.now().plusDays(30));
        // Ghi thẳng vào sổ, KHÔNG publish event — mô phỏng "listener chết giữa chừng".
        LocalDateTime receivedAt = LocalDateTime.now().minusHours(3);
        assertEquals(1, webhookEventRepository.insertIfAbsent(eventId, FakePaymentGateway.PROVIDER, "transaction.completed", body, receivedAt));
        String muxId = "mux_" + UUID.randomUUID();
        assertEquals(1, webhookEventRepository.insertIfAbsent(muxId, "mux", "video.asset.ready", "{}", receivedAt));

        janitor.reenqueueUnprocessedWebhooks(LocalDateTime.now());
        awaitUntil("webhook phát lại được xử lý", () -> statusOf(subId) == SubscriptionStatus.ACTIVE);
        awaitUntil("đóng dấu processedAt", () -> webhookEventRepository.findById(eventId).orElseThrow().getProcessedAt() != null);
        settle();
        assertNull(webhookEventRepository.findById(muxId).orElseThrow().getProcessedAt(), "sweep billing không đụng webhook Mux");
    }

    // =====================================================================================================
    // code
    // =====================================================================================================

    @Test
    void redeemingACodeCoversValidRevokedExhaustedAndRepeatedPaths() throws Exception {
        User admin = newUser("lc_code_admin", UserRole.ADMIN);
        Owner a = owner("lc_code_a");
        Owner b = owner("lc_code_b");
        Owner c = owner("lc_code_c");

        MvcResult created = mockMvc.perform(post("/api/v1/admin/billing/codes").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("planCode", "AGENCY", "durationDays", 30, "maxUses", 2, "note", "chiến dịch F"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maxUses").value(2))
                .andReturn();
        JsonNode codeNode = objectMapper.readTree(created.getResponse().getContentAsString()).path("data");
        String code = codeNode.path("code").asString();
        String codeId = codeNode.path("id").asString();
        assertTrue(code.matches("^[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{12}$"), "bảng chữ bỏ 0/O/1/I/L: " + code);

        // Người thường không phát code được.
        mockMvc.perform(post("/api/v1/admin/billing/codes").with(csrf())
                        .header("Authorization", a.bearer).contentType("application/json")
                        .content(json(Map.of("planCode", "AGENCY", "durationDays", 30, "note", "x"))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));

        // (1) hợp lệ — A chưa có gói ⇒ ACTIVE 30 ngày trên AGENCY.
        mockMvc.perform(post(base(a) + "/redeem").with(csrf()).header("Authorization", a.bearer)
                        .contentType("application/json").content(json(Map.of("code", code.toLowerCase()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.planCode").value("AGENCY"));
        PlanSubscription sa = subscriptionRepository.findByOwnerProfileId(a.profile.getId()).orElseThrow();
        assertEquals(LocalDateTime.now().plusDays(30).truncatedTo(ChronoUnit.HOURS), sa.getCurrentPeriodEnd().truncatedTo(ChronoUnit.HOURS));
        assertTrue(redemptionRepository.existsByCodeIdAndProfileId(codeId, a.profile.getId()));
        assertEquals(1, codeRepository.findById(codeId).orElseThrow().getUsedCount());
        assertEquals(EntitlementStatus.ACTIVE, entitlementsService.getEntitlements(a.profile.getId()).status());

        // (2) nhập lại cùng code ⇒ 1280.
        mockMvc.perform(post(base(a) + "/redeem").with(csrf()).header("Authorization", a.bearer)
                        .contentType("application/json").content(json(Map.of("code", code))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1280));

        // (3) B tiêu lượt thứ hai — có gói thử đang chạy ⇒ nối dài từ cuối kỳ hiện tại, không từ hôm nay.
        PlanSubscription sb = seedSubscription(b.profile, PlanCode.STUDIO, SubscriptionStatus.TRIALING, null);
        sb.setTrialEndsAt(LocalDateTime.now().plusDays(5));
        sb.setCurrentPeriodEnd(LocalDateTime.now().plusDays(5));
        subscriptionRepository.save(sb);
        mockMvc.perform(post(base(b) + "/redeem").with(csrf()).header("Authorization", b.bearer)
                        .contentType("application/json").content(json(Map.of("code", code))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.planCode").value("AGENCY"));
        PlanSubscription sbAfter = subscriptionRepository.findById(sb.getId()).orElseThrow();
        assertEquals(SubscriptionStatus.ACTIVE, sbAfter.getStatus());
        assertEquals(LocalDateTime.now().plusDays(35).truncatedTo(ChronoUnit.HOURS), sbAfter.getCurrentPeriodEnd().truncatedTo(ChronoUnit.HOURS));
        assertEquals(2, codeRepository.findById(codeId).orElseThrow().getUsedCount());

        // (4) C — hết lượt ⇒ 1279 (một mã lỗi cho mọi lý do, chặn dò code).
        mockMvc.perform(post(base(c) + "/redeem").with(csrf()).header("Authorization", c.bearer)
                        .contentType("application/json").content(json(Map.of("code", code))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1279));
        // (5) code không tồn tại ⇒ cùng 1279.
        mockMvc.perform(post(base(c) + "/redeem").with(csrf()).header("Authorization", c.bearer)
                        .contentType("application/json").content(json(Map.of("code", "ZZZZZZZZZZZZ"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1279));
        // (6) thu hồi ⇒ 1279 dù còn lượt.
        String revokedCode = mockMvc.perform(post("/api/v1/admin/billing/codes").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("planCode", "STUDIO", "durationDays", 7, "maxUses", 5, "note", "sẽ thu hồi"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode revokedNode = objectMapper.readTree(revokedCode).path("data");
        mockMvc.perform(post("/api/v1/admin/billing/codes/" + revokedNode.path("id").asString() + "/revoke").with(csrf())
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revokedAt").exists());
        mockMvc.perform(post(base(c) + "/redeem").with(csrf()).header("Authorization", c.bearer)
                        .contentType("application/json").content(json(Map.of("code", revokedNode.path("code").asString()))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1279));
        assertTrue(subscriptionRepository.findByOwnerProfileId(c.profile.getId()).isEmpty(), "không lượt nào thắng ⇒ C vẫn không có gói");
        // (7) sai định dạng ⇒ 400 từ bean validation, không chạm DB.
        mockMvc.perform(post(base(c) + "/redeem").with(csrf()).header("Authorization", c.bearer)
                        .contentType("application/json").content(json(Map.of("code", "AB"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aCodeCannotBeStackedOnAPaddleBackedActiveSubscription() throws Exception {
        Owner o = owner("lc_code_paddle");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        s.setPaddleSubscriptionId("sub_pd_" + s.getId());
        subscriptionRepository.save(s);
        PlanRedemptionCode rc = codeRepository.save(PlanRedemptionCode.builder()
                .code("STACKTEST" + UUID.randomUUID().toString().replaceAll("[^A-Za-z2-9]", "").substring(0, 3).toUpperCase())
                .planCode(PlanCode.AGENCY).durationDays(30).maxUses(1).note("stack").createdById("t").createdAt(LocalDateTime.now()).build());
        mockMvc.perform(post(base(o) + "/redeem").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("code", rc.getCode()))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1281));
        assertEquals(0, codeRepository.findById(rc.getId()).orElseThrow().getUsedCount(), "bị chặn TRƯỚC khi tiêu lượt");
    }

    // =====================================================================================================
    // override
    // =====================================================================================================

    @Test
    void overrideReplacesTheSeatCapAndStopsCountingOnceExpiredOrCleared() throws Exception {
        User admin = newUser("lc_override_admin", UserRole.ADMIN);
        Owner o = owner("lc_override");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        // Studio: 5 ghế. Chủ đã chiếm 1; thêm 4 USER ⇒ đầy.
        for (int i = 0; i < 4; i++) {
            grant(newUser("lc_override_u" + i, UserRole.USER), o.profile, ProfileRole.USER);
        }
        assertEquals(ErrorCode.BILLING_SEAT_CAP_EXCEEDED,
                assertThrows(AppException.class, () -> inTx(() -> quotaService.assertCanAddSeat(o.profile.getId()))).getErrorCode());

        // Note trống ⇒ 400 trước khi chạm DB (CHECK plan_subscription_override_needs_note là hàng rào thứ hai).
        mockMvc.perform(put("/api/v1/admin/billing/subscriptions/" + s.getId() + "/override").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("seats", 20, "note", " "))))
                .andExpect(status().isBadRequest());
        // Không seats lẫn storage ⇒ 400.
        mockMvc.perform(put("/api/v1/admin/billing/subscriptions/" + s.getId() + "/override").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("note", "rỗng"))))
                .andExpect(status().isBadRequest());
        // OWNER thường không override được.
        mockMvc.perform(put("/api/v1/admin/billing/subscriptions/" + s.getId() + "/override").with(csrf())
                        .header("Authorization", o.bearer).contentType("application/json")
                        .content(json(Map.of("seats", 20, "note", "tự cấp"))))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/v1/admin/billing/subscriptions/" + s.getId() + "/override").with(csrf())
                        .header("Authorization", bearer(admin)).contentType("application/json")
                        .content(json(Map.of("seats", 20, "note", "khách lớn, hợp đồng riêng"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasOverride").value(true))
                .andExpect(jsonPath("$.data.overrideSeats").value(20));
        assertEquals(20, entitlementsService.getEntitlements(o.profile.getId()).seatLimit(), "trần THAY THẾ, không 5+20");
        inTx(() -> quotaService.assertCanAddSeat(o.profile.getId()));
        assertTrue(eventRepository.existsBySubscriptionIdAndType(s.getId(), "override_granted"));

        // Override hết hạn ⇒ trần quay về gói (lỗi tìm thấy ở EntitlementsCalculatorTest, sửa ở Giai đoạn F).
        PlanSubscription withOverride = subscriptionRepository.findById(s.getId()).orElseThrow();
        withOverride.setOverrideUntil(LocalDateTime.now().minusMinutes(1));
        subscriptionRepository.save(withOverride);
        assertEquals(5, entitlementsService.getEntitlements(o.profile.getId()).seatLimit());
        assertEquals(ErrorCode.BILLING_SEAT_CAP_EXCEEDED,
                assertThrows(AppException.class, () -> inTx(() -> quotaService.assertCanAddSeat(o.profile.getId()))).getErrorCode());

        // Override còn hạn giữ thuê bao ĐÃ HẾT KỲ ở ACTIVE; gỡ override ⇒ GRACE ngay.
        withOverride = subscriptionRepository.findById(s.getId()).orElseThrow();
        withOverride.setOverrideUntil(LocalDateTime.now().plusDays(3));
        withOverride.setCurrentPeriodEnd(LocalDateTime.now().minusDays(1));
        subscriptionRepository.save(withOverride);
        assertEquals(EntitlementStatus.ACTIVE, entitlementsService.getEntitlements(o.profile.getId()).status());
        mockMvc.perform(delete("/api/v1/admin/billing/subscriptions/" + s.getId() + "/override").with(csrf())
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.hasOverride").value(false));
        assertEquals(EntitlementStatus.GRACE, entitlementsService.getEntitlements(o.profile.getId()).status());
        assertTrue(eventRepository.existsBySubscriptionIdAndType(s.getId(), "override_cleared"));
    }

    // =====================================================================================================
    // pool
    // =====================================================================================================

    @Test
    void theFourthProfileOnAnAgencyPoolIsRejectedAndMembersResolveThroughThePool() throws Exception {
        Owner o = owner("lc_pool");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.AGENCY, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        Profile p2 = newProfile();
        Profile p3 = newProfile();
        Profile p4 = newProfile();
        for (Profile p : List.of(p2, p3, p4)) {
            grant(o.user, p, ProfileRole.OWNER);
        }
        for (Profile p : List.of(p2, p3)) {
            mockMvc.perform(post(base(o) + "/pool/members").with(csrf()).header("Authorization", o.bearer)
                            .contentType("application/json").content(json(Map.of("profileId", p.getId()))))
                    .andExpect(status().isOk());
        }
        assertEquals(3, memberRepository.countBySubscriptionId(s.getId()));
        mockMvc.perform(post(base(o) + "/pool/members").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("profileId", p4.getId()))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1277));
        // Gắn lại profile đã ở pool ⇒ 1278.
        mockMvc.perform(post(base(o) + "/pool/members").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("profileId", p2.getId()))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1278));

        // Thành viên pool nhìn thấy gói của chủ, không phải chủ.
        Entitlements e2 = entitlementsService.getEntitlements(p2.getId());
        assertEquals(PlanCode.AGENCY, e2.planCode());
        assertEquals(o.profile.getId(), e2.ownerProfileId());
        mockMvc.perform(get("/api/v1/profiles/" + p2.getId() + "/billing/entitlements").header("Authorization", o.bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isOwner").value(false))
                .andExpect(jsonPath("$.data.planCode").value("AGENCY"));
        mockMvc.perform(get("/api/v1/profiles/" + p2.getId() + "/billing/subscription").header("Authorization", o.bearer))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1268));
        // Thành viên pool không mua gói riêng / không thử được khi đang ở pool.
        mockMvc.perform(post("/api/v1/profiles/" + p2.getId() + "/billing/trial").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1269));
        mockMvc.perform(get(base(o) + "/usage").header("Authorization", o.bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.poolProfiles").value(3))
                .andExpect(jsonPath("$.data.profilesIncluded").value(3));

        // Gỡ ⇒ chỗ trống, p4 vào được; chủ không tự gỡ mình.
        mockMvc.perform(delete(base(o) + "/pool/members/" + p3.getId()).with(csrf()).header("Authorization", o.bearer))
                .andExpect(status().isOk());
        assertEquals(EntitlementStatus.LOCKED, entitlementsService.getEntitlements(p3.getId()).status());
        mockMvc.perform(delete(base(o) + "/pool/members/" + o.profile.getId()).with(csrf()).header("Authorization", o.bearer))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(base(o) + "/pool/members").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("profileId", p4.getId()))))
                .andExpect(status().isOk());
    }

    // =====================================================================================================
    // công tắc tổng
    // =====================================================================================================

    @Test
    void theEnforcementSwitchPassesBeforeTheDateBlocksAfterAndFailsOpenOnGarbage() throws Exception {
        Owner o = owner("lc_switch");
        String pid = o.profile.getId();

        properties.setEnforcementStart("");
        entitlementsService.assertWriteAllowed(pid);
        entitlementsService.requireFeature(pid, "FINANCE_SUITE");
        inTx(() -> quotaService.assertCanAddSeat(pid));
        mockMvc.perform(get(base(o) + "/entitlements").header("Authorization", o.bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("LOCKED"))
                .andExpect(jsonPath("$.data.enforced").value(false))
                .andExpect(jsonPath("$.data.readOnly").value(false));

        properties.setEnforcementStart("2099-01-01T00:00:00");
        entitlementsService.assertWriteAllowed(pid);
        mockMvc.perform(get(base(o) + "/entitlements").header("Authorization", o.bearer))
                .andExpect(jsonPath("$.data.enforced").value(false))
                .andExpect(jsonPath("$.data.enforcementStart").value("2099-01-01T00:00:00"));

        properties.setEnforcementStart(ENFORCED_SINCE);
        assertEquals(ErrorCode.BILLING_LOCKED, assertThrows(AppException.class, () -> entitlementsService.assertWriteAllowed(pid)).getErrorCode());
        assertEquals(ErrorCode.BILLING_LOCKED, assertThrows(AppException.class, () -> entitlementsService.requireFeature(pid, "VELOX")).getErrorCode());
        assertEquals(ErrorCode.BILLING_SEAT_CAP_EXCEEDED, assertThrows(AppException.class, () -> inTx(() -> quotaService.assertCanAddSeat(pid))).getErrorCode(),
                "LOCKED ⇒ trần 0 ghế");
        mockMvc.perform(get(base(o) + "/entitlements").header("Authorization", o.bearer))
                .andExpect(jsonPath("$.data.enforced").value(true))
                .andExpect(jsonPath("$.data.readOnly").value(true));

        properties.setEnforcementStart("2026-13-45T99:00:00");
        entitlementsService.assertWriteAllowed(pid);
        mockMvc.perform(get(base(o) + "/entitlements").header("Authorization", o.bearer))
                .andExpect(jsonPath("$.data.enforced").value(false))
                .andExpect(jsonPath("$.data.enforcementStart").doesNotExist());
    }

    // =====================================================================================================
    // đổi gói
    // =====================================================================================================

    @Test
    void downgradeWaitsForTheWebhookThenTheLowerCapBlocksNewSeatsWithoutDeletingAnything() throws Exception {
        Owner o = owner("lc_downgrade");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.AGENCY, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        s.setPaddleSubscriptionId("sub_pd_" + s.getId());
        s.setPaddleCustomerId("ctm_test");
        subscriptionRepository.save(s);
        fakeGateway.putSubscription(new GatewaySubscriptionSnapshot(s.getPaddleSubscriptionId(), "ctm_test", "active", s.getCurrentPeriodEnd(), null));
        // 8 ghế đang dùng (chủ + 7) — hợp lệ với Agency 15, vượt Studio 5.
        for (int i = 0; i < 7; i++) {
            grant(newUser("lc_downgrade_u" + i, UserRole.USER), o.profile, ProfileRole.USER);
        }
        inTx(() -> quotaService.assertCanAddSeat(o.profile.getId()));

        mockMvc.perform(post(base(o) + "/change-plan").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.planCode").value("AGENCY"));
        assertEquals(PlanCode.AGENCY, subscriptionRepository.findById(s.getId()).orElseThrow().getPlanCode(), "D9: xuống gói áp CUỐI KỲ, DB chưa đổi");
        assertTrue(eventRepository.existsBySubscriptionIdAndType(s.getId(), "plan_downgrade_scheduled"));

        // Paddle báo hiệu lực: subscription.updated mang planCode mới.
        String eventId = "evt_" + UUID.randomUUID();
        String body = subscriptionEvent(eventId, "subscription.updated", s.getPaddleSubscriptionId(), s.getId(), "active", "STUDIO",
                LocalDateTime.now().plusDays(50));
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
        awaitUntil("gói đổi sang STUDIO", () -> subscriptionRepository.findById(s.getId()).orElseThrow().getPlanCode() == PlanCode.STUDIO);

        // ⚠️ ĐỔI HÀNH VI 2026-09-10 (H24, chủ dự án chốt "giữ quyền tới cuối kỳ"). Trước đây test này ghim
        // "webhook về ⇒ trần tụt ngay xuống 5". Nay KHÔNG còn đúng, và đó là chủ đích: khách đã trả tiền trọn
        // kỳ AGENCY nên giữ trần 15 tới hết kỳ; `planCode` vẫn đi theo cổng để đối soát (c) không WARN giả.
        Entitlements e = entitlementsService.getEntitlements(o.profile.getId());
        assertEquals(15, e.seatLimit(), "H24: còn hạn giữ quyền ⇒ vẫn trần AGENCY");
        assertEquals(PlanCode.AGENCY, e.planCode(), "quyền theo gói giữ lại, không theo gói cổng");
        assertEquals(EntitlementStatus.ACTIVE, e.status());
        inTx(() -> quotaService.assertCanAddSeat(o.profile.getId()));  // còn hạn ⇒ vẫn thêm được ghế

        // Cron cắt đúng mốc (KHÔNG chờ webhook — sẽ chẳng có webhook nào cho mốc này). Từ đây mới là trần STUDIO.
        janitor.expireByTime(s.getCurrentPeriodEnd().plusMinutes(1));
        Entitlements afterCut = entitlementsService.getEntitlements(o.profile.getId());
        assertEquals(5, afterCut.seatLimit(), "hết hạn giữ quyền ⇒ trần tụt về STUDIO");
        assertEquals(ErrorCode.BILLING_SEAT_CAP_EXCEEDED,
                assertThrows(AppException.class, () -> inTx(() -> quotaService.assertCanAddSeat(o.profile.getId()))).getErrorCode());
        assertEquals(8, profileAccessRepository.findByProfileId(o.profile.getId()).size(), "D6: vượt trần chỉ KHOÁ THÊM, không xoá ai");
        mockMvc.perform(get(base(o) + "/usage").header("Authorization", o.bearer))
                .andExpect(jsonPath("$.data.seatsUsed").value(8))
                .andExpect(jsonPath("$.data.seatLimit").value(5));

        // Lên gói lại ⇒ quyền mới NGAY, không chờ webhook.
        mockMvc.perform(post(base(o) + "/change-plan").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("planCode", "AGENCY", "billingInterval", "YEAR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.planCode").value("AGENCY"))
                .andExpect(jsonPath("$.data.billingInterval").value("YEAR"));
        inTx(() -> quotaService.assertCanAddSeat(o.profile.getId()));
        assertTrue(eventRepository.existsBySubscriptionIdAndType(s.getId(), "plan_upgraded"));
    }

    @Test
    void changingPlanRequiresAPaddleBackedActiveSubscription() throws Exception {
        Owner o = owner("lc_changeplan_trial");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.TRIALING, null);
        s.setTrialEndsAt(LocalDateTime.now().plusDays(5));
        subscriptionRepository.save(s);
        mockMvc.perform(post(base(o) + "/change-plan").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("planCode", "AGENCY", "billingInterval", "MONTH"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1281));
        // Đang thử thì checkout lại là hợp lệ: ghi ý định, status vẫn TRIALING.
        mockMvc.perform(post(base(o) + "/checkout").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("planCode", "AGENCY", "billingInterval", "MONTH"))))
                .andExpect(status().isOk());
        PlanSubscription after = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertEquals(SubscriptionStatus.TRIALING, after.getStatus());
        assertEquals(PlanCode.AGENCY, after.getPlanCode());
        // Ghế mua thêm vượt cap gói ⇒ 1273 ngay tại checkout.
        mockMvc.perform(post(base(o) + "/checkout").with(csrf()).header("Authorization", o.bearer)
                        .contentType("application/json").content(json(Map.of("planCode", "STUDIO", "billingInterval", "MONTH", "extraSeats", 6))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1273));
    }

    @Test
    void subscriptionCanceledWebhookRecordsCanceledAtAndKeepsThePaidPeriod() throws Exception {
        Owner o = owner("lc_sub_canceled");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(9));
        s.setPaddleSubscriptionId("sub_pd_" + s.getId());
        subscriptionRepository.save(s);
        String eventId = "evt_" + UUID.randomUUID();
        // Không có custom_data — khớp qua paddleSubscriptionId (đường phụ của resolve()).
        String body = subscriptionEvent(eventId, "subscription.canceled", s.getPaddleSubscriptionId(), null, "canceled", null, null);
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
        awaitUntil("CANCELED", () -> statusOf(s.getId()) == SubscriptionStatus.CANCELED);
        PlanSubscription c = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertNotNull(c.getCanceledAt());
        assertEquals(EntitlementStatus.ACTIVE, entitlementsService.getEntitlements(o.profile.getId()).status(), "D9: dùng nốt kỳ đã trả");
    }

    // =====================================================================================================
    // OC A1 (OPEN_ITEMS N47-2): custom_data do khách tự đặt được ⇒ không được thắng id Paddle đã gắn
    // =====================================================================================================

    /**
     * {@code custom_data} ghi lúc tạo checkout — nếu Paddle.js cho khách tự đặt nó, một thuê bao Paddle KHÁC có thể mang
     * {@code subscriptionId} của nạn nhân. Sự kiện {@code subscription.*} có {@code data.id} là id Paddle thật; thuê bao
     * nạn nhân đã gắn id khác ⇒ sự kiện không được đụng tới nó (huỷ, đổi gói theo custom_data).
     */
    @Test
    void aSubscriptionEventOfAnotherPaddleSubscriptionCannotCancelOrReplanTheVictimNamedInCustomData() throws Exception {
        Owner victim = owner("lc_oc_victim");
        PlanSubscription a = seedSubscription(victim.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        a.setPaddleSubscriptionId("sub_pd_victim_" + a.getId());
        subscriptionRepository.save(a);

        String eventId = "evt_" + UUID.randomUUID();
        String body = subscriptionEvent(eventId, "subscription.canceled", "sub_pd_attacker_" + UUID.randomUUID(), a.getId(),
                "canceled", "SCALE", null);
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
        awaitUntil("webhook đóng dấu", () -> webhookEventRepository.findById(eventId).orElseThrow().getProcessedAt() != null);

        PlanSubscription after = subscriptionRepository.findById(a.getId()).orElseThrow();
        assertEquals(SubscriptionStatus.ACTIVE, after.getStatus(), "sự kiện của thuê bao Paddle khác không được huỷ nạn nhân");
        assertNull(after.getCanceledAt());
        assertEquals(PlanCode.STUDIO, after.getPlanCode(), "custom_data.planCode của kẻ khác không được đổi gói nạn nhân");
        assertEquals("sub_pd_victim_" + a.getId(), after.getPaddleSubscriptionId());
        assertFalse(eventRepository.existsBySubscriptionIdAndType(a.getId(), "canceled"));
    }

    /** Id Paddle của sự kiện khớp một thuê bao đã lưu ⇒ đó là đích, custom_data trỏ đi đâu cũng bị bỏ qua. */
    @Test
    void aSubscriptionEventIsMatchedByItsPaddleIdEvenWhenCustomDataNamesAnotherSubscription() throws Exception {
        Owner victim = owner("lc_oc_victim2");
        PlanSubscription a = seedSubscription(victim.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        a.setPaddleSubscriptionId("sub_pd_a_" + a.getId());
        subscriptionRepository.save(a);
        Owner attacker = owner("lc_oc_attacker2");
        PlanSubscription b = seedSubscription(attacker.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        b.setPaddleSubscriptionId("sub_pd_b_" + b.getId());
        subscriptionRepository.save(b);

        String eventId = "evt_" + UUID.randomUUID();
        String body = subscriptionEvent(eventId, "subscription.canceled", b.getPaddleSubscriptionId(), a.getId(),
                "canceled", null, null);
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
        awaitUntil("thuê bao của chính id Paddle bị huỷ", () -> statusOf(b.getId()) == SubscriptionStatus.CANCELED);
        assertEquals(SubscriptionStatus.ACTIVE, statusOf(a.getId()), "custom_data trỏ nạn nhân nhưng id Paddle là của B");
    }

    /** Cùng lỗ ở nhánh {@code transaction.*}: thanh toán hỏng của thuê bao khác không đẩy nạn nhân sang PAST_DUE. */
    @Test
    void aFailedTransactionOfAnotherPaddleSubscriptionDoesNotMoveTheVictimToPastDue() throws Exception {
        Owner victim = owner("lc_oc_victim3");
        PlanSubscription a = seedSubscription(victim.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        a.setPaddleSubscriptionId("sub_pd_v3_" + a.getId());
        subscriptionRepository.save(a);

        String eventId = "evt_" + UUID.randomUUID();
        String txnId = "txn_oc_" + eventId;
        String body = transactionEvent(eventId, "transaction.payment_failed", txnId, "sub_pd_other_" + UUID.randomUUID(),
                a.getId(), null, "990000", null);
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
        awaitUntil("webhook đóng dấu", () -> webhookEventRepository.findById(eventId).orElseThrow().getProcessedAt() != null);

        assertEquals(SubscriptionStatus.ACTIVE, statusOf(a.getId()));
        assertFalse(eventRepository.existsBySubscriptionIdAndType(a.getId(), "payment_failed"));
        GatewayTransaction txn = transactionRepository.findByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, txnId).orElseThrow();
        assertNull(txn.getSubscriptionId(), "không khớp ⇒ ghi sổ chờ đối chiếu tay, không gán cho nạn nhân");
    }

    // =====================================================================================================
    // OPEN_ITEMS N72 (E2E_BILLING_FIX_CHECKLIST B): webhook tới dồn, sự kiện cũ tới trễ, phát lại đôi, va request người dùng
    // =====================================================================================================

    /**
     * B6 — Paddle bắn created/activated/completed gần như cùng lúc. Trước B mỗi sự kiện chạy trong listener riêng, đọc cùng
     * {@code @Version} rồi va nhau: kẻ thua ném OptimisticLock, nằm {@code processedAt = NULL} chờ sweep ≥ 1 giờ (e2e: 12/13).
     * Năm thuê bao một lượt để cuộc đua chắc chắn xảy ra.
     */
    @Test
    void aBurstOfEventsForOneSubscriptionIsAllProcessedWithoutWaitingForTheSweep() throws Exception {
        List<String> subIds = new java.util.ArrayList<>();
        List<String> eventIds = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Owner o = owner("lc_burst" + i);
            String subId = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.PENDING, null).getId();
            subIds.add(subId);
            String paddleId = "sub_pd_burst_" + subId;
            LocalDateTime periodEnd = LocalDateTime.now().plusDays(30);
            String created = "evt_" + UUID.randomUUID();
            String activated = "evt_" + UUID.randomUUID();
            String completed = "evt_" + UUID.randomUUID();
            for (String body : List.of(
                    subscriptionEvent(created, "subscription.created", paddleId, subId, "active", "STUDIO", periodEnd),
                    subscriptionEvent(activated, "subscription.activated", paddleId, subId, "active", "STUDIO", periodEnd),
                    transactionEvent(completed, "transaction.completed", "txn_burst_" + completed, paddleId, subId, "STUDIO",
                            "990000", periodEnd))) {
                mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                                .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                        .andExpect(status().isOk());
            }
            eventIds.addAll(List.of(created, activated, completed));
        }
        for (String eventId : eventIds) {
            awaitUntil("webhook " + eventId + " được xử lý ngay, không chờ sweep",
                    () -> webhookEventRepository.findById(eventId).orElseThrow().getProcessedAt() != null);
        }
        for (String subId : subIds) {
            PlanSubscription s = subscriptionRepository.findById(subId).orElseThrow();
            assertEquals(SubscriptionStatus.ACTIVE, s.getStatus());
            assertEquals("sub_pd_burst_" + subId, s.getPaddleSubscriptionId());
        }
    }

    /**
     * B3 — Paddle không bảo đảm thứ tự. Một {@code subscription.updated} (status {@code active}) xảy ra TRƯỚC lượt huỷ nhưng
     * tới SAU không được kéo thuê bao đã huỷ về ACTIVE: so {@code occurred_at} với sự kiện {@code subscription.*} mới nhất đã áp.
     */
    @Test
    void anOlderSubscriptionEventArrivingLateDoesNotOverwriteANewerOne() throws Exception {
        Owner o = owner("lc_order");
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(9));
        s.setPaddleSubscriptionId("sub_pd_order_" + s.getId());
        subscriptionRepository.save(s);
        LocalDateTime now = LocalDateTime.now();

        String canceled = "evt_" + UUID.randomUUID();
        deliver(at(subscriptionEvent(canceled, "subscription.canceled", s.getPaddleSubscriptionId(), null, "canceled", null, null), now));
        awaitUntil("CANCELED", () -> statusOf(s.getId()) == SubscriptionStatus.CANCELED);

        String stale = "evt_" + UUID.randomUUID();
        deliver(at(subscriptionEvent(stale, "subscription.updated", s.getPaddleSubscriptionId(), null, "active", null,
                LocalDateTime.now().plusDays(40)), now.minusMinutes(1)));
        awaitUntil("sự kiện cũ được ack", () -> webhookEventRepository.findById(stale).orElseThrow().getProcessedAt() != null);

        PlanSubscription after = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertEquals(SubscriptionStatus.CANCELED, after.getStatus(), "sự kiện cũ hơn không đè trạng thái của sự kiện mới hơn");
        assertNotNull(after.getCanceledAt());
        assertFalse(eventRepository.findBySubscriptionIdOrderByOccurredAtDesc(s.getId(), org.springframework.data.domain.PageRequest.of(0, 20))
                .stream().anyMatch(e -> stale.equals(e.getWebhookEventId())), "sự kiện cũ không ghi sổ chuyển trạng thái");
    }

    /**
     * B4 — sweep nay nhặt sự kiện chưa xử lý sau vài PHÚT (không còn 1 giờ), nên phát lại trùng (sweep đè lên listener đang
     * chạy, hoặc hai lượt sweep) phải vô hại: mỗi sự kiện áp đúng một lần, sổ tiền một dòng, sổ chuyển trạng thái một dòng.
     */
    @Test
    void theSweepPicksUpAMinutesOldEventAndADoubleRedeliveryAppliesItOnce() throws Exception {
        Owner o = owner("lc_replay2");
        String subId = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.PENDING, null).getId();
        String paddleId = "sub_pd_replay2_" + subId;
        LocalDateTime periodEnd = LocalDateTime.now().plusDays(30);
        String txnEvent = "evt_" + UUID.randomUUID();
        String subEvent = "evt_" + UUID.randomUUID();
        LocalDateTime receivedAt = LocalDateTime.now().minusMinutes(10);
        assertEquals(1, webhookEventRepository.insertIfAbsent(txnEvent, FakePaymentGateway.PROVIDER, "transaction.completed",
                transactionEvent(txnEvent, "transaction.completed", "txn_replay2_" + txnEvent, paddleId, subId, "STUDIO", "990000", periodEnd),
                receivedAt));
        assertEquals(1, webhookEventRepository.insertIfAbsent(subEvent, FakePaymentGateway.PROVIDER, "subscription.updated",
                subscriptionEvent(subEvent, "subscription.updated", paddleId, subId, "active", "STUDIO", periodEnd), receivedAt));

        LocalDateTime now = LocalDateTime.now();
        janitor.reenqueueUnprocessedWebhooks(now);
        janitor.reenqueueUnprocessedWebhooks(now);
        awaitUntil("sự kiện 10 phút tuổi được phát lại", () -> statusOf(subId) == SubscriptionStatus.ACTIVE);
        awaitUntil("đóng dấu cả hai", () -> webhookEventRepository.findById(txnEvent).orElseThrow().getProcessedAt() != null
                && webhookEventRepository.findById(subEvent).orElseThrow().getProcessedAt() != null);
        settle();

        assertEquals(1, transactionRepository.findByProfileIdOrderByOccurredAtDesc(o.profile.getId(),
                org.springframework.data.domain.PageRequest.of(0, 10)).size(), "sổ tiền chống trùng");
        List<SubscriptionEvent> events = eventRepository.findBySubscriptionIdOrderByOccurredAtDesc(subId,
                org.springframework.data.domain.PageRequest.of(0, 20));
        assertEquals(1, events.stream().filter(e -> subEvent.equals(e.getWebhookEventId())).count(), "subscription.* áp đúng một lần");
        // 0 hoặc 1: nếu subscription.updated áp trước thì thuê bao đã ACTIVE, transaction.completed không chuyển trạng thái nữa.
        assertTrue(events.stream().filter(e -> txnEvent.equals(e.getWebhookEventId())).count() <= 1, "transaction.* không áp hai lần");
    }

    /**
     * B2b — request người dùng ghi CÙNG dòng thuê bao với webhook đang chạy. Trước B: một bên va {@code @Version}; nếu bên thua
     * là request thì người dùng nhận 500. Nay cả hai nạp dòng bằng {@code SELECT … FOR UPDATE} ⇒ chờ nhau, không ai thua.
     */
    @Test
    void aUserCancelRacingAWebhookNeverFailsAndBothApply() throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 6; i++) {
                Owner o = owner("lc_race" + i);
                PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
                s.setPaddleSubscriptionId("sub_pd_race_" + s.getId());
                subscriptionRepository.save(s);
                String eventId = "evt_" + UUID.randomUUID();
                String body = subscriptionEvent(eventId, "subscription.updated", s.getPaddleSubscriptionId(), null, "active", null,
                        LocalDateTime.now().plusDays(50));
                java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
                java.util.concurrent.Future<?> hook = pool.submit(() -> {
                    go.await();
                    return mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                            .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body))).andReturn();
                });
                java.util.concurrent.Future<MvcResult> cancel = pool.submit(() -> {
                    go.await();
                    return mockMvc.perform(post(base(o) + "/cancel").with(csrf()).header("Authorization", o.bearer)).andReturn();
                });
                go.countDown();
                hook.get(15, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(200, cancel.get(15, java.util.concurrent.TimeUnit.SECONDS).getResponse().getStatus(),
                        "lượt " + i + ": huỷ không được ăn 500 vì webhook chạy cùng lúc");
                awaitUntil("webhook đua " + i, () -> webhookEventRepository.findById(eventId).orElseThrow().getProcessedAt() != null);
                PlanSubscription after = subscriptionRepository.findById(s.getId()).orElseThrow();
                assertNotNull(after.getCanceledAt(), "lượt " + i + ": ý định huỷ còn nguyên");
                assertEquals(LocalDateTime.now().plusDays(50).toLocalDate(), after.getCurrentPeriodEnd().toLocalDate(),
                        "lượt " + i + ": kỳ mới của webhook còn nguyên");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // =====================================================================================================
    // N71 + N73 + Resume (E2E_BILLING_FIX_CHECKLIST C, bảng §0.1)
    // =====================================================================================================

    private PlanSubscription seedPaddleSubscription(Owner o, SubscriptionStatus status, LocalDateTime periodEnd, String paddleId) {
        PlanSubscription s = seedSubscription(o.profile, PlanCode.STUDIO, status, periodEnd);
        s.setPaddleSubscriptionId(paddleId);
        s.setPaddleCustomerId("ctm_test");
        return subscriptionRepository.save(s);
    }

    private org.springframework.test.web.servlet.ResultActions postBilling(Owner o, String path, Map<String, ?> body) throws Exception {
        var req = post(base(o) + path).with(csrf()).header("Authorization", o.bearer);
        if (body != null) {
            req = req.contentType("application/json").content(json(body));
        }
        return mockMvc.perform(req);
    }

    private List<String> eventTypes(String subId) {
        return eventRepository.findBySubscriptionIdOrderByOccurredAtDesc(subId, org.springframework.data.domain.PageRequest.of(0, 50))
                .stream().map(SubscriptionEvent::getType).toList();
    }

    /** C5/C10 — huỷ cuối kỳ rồi "Tiếp tục gói": gỡ lịch huỷ, không thu tiền, kỳ sau gia hạn như cũ. */
    @Test
    void cancelAtPeriodEndThenResumeKeepsTheSubscriptionAndItRenewsNormally() throws Exception {
        Owner o = owner("lc_resume");
        LocalDateTime periodEnd = LocalDateTime.now().plusDays(12);
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, periodEnd, "sub_pd_resume_" + UUID.randomUUID());

        postBilling(o, "/cancel", null).andExpect(status().isOk()).andExpect(jsonPath("$.data.canceledAt").isNotEmpty());
        postBilling(o, "/resume", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.canceledAt").isEmpty());
        PlanSubscription resumed = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertNull(resumed.getCanceledAt());
        assertEquals(periodEnd.truncatedTo(ChronoUnit.SECONDS), resumed.getCurrentPeriodEnd().truncatedTo(ChronoUnit.SECONDS),
                "Resume không đổi ngày gia hạn");
        assertTrue(eventTypes(s.getId()).contains("cancel_revoked"));

        // C9: Paddle xác nhận (scheduled_change: null) rồi tự gia hạn kỳ sau.
        String confirm = "evt_" + UUID.randomUUID();
        deliver(subscriptionEvent(confirm, "subscription.updated", s.getPaddleSubscriptionId(), null, "active", null, periodEnd));
        awaitUntil("xác nhận resume", () -> webhookEventRepository.findById(confirm).orElseThrow().getProcessedAt() != null);
        String renew = "evt_" + UUID.randomUUID();
        deliver(subscriptionEvent(renew, "subscription.updated", s.getPaddleSubscriptionId(), null, "active", null, periodEnd.plusMonths(1)));
        awaitUntil("gia hạn", () -> webhookEventRepository.findById(renew).orElseThrow().getProcessedAt() != null);
        PlanSubscription renewed = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertEquals(SubscriptionStatus.ACTIVE, renewed.getStatus());
        assertNull(renewed.getCanceledAt());
        assertEquals(periodEnd.plusMonths(1).toLocalDate(), renewed.getCurrentPeriodEnd().toLocalDate());
    }

    /** C5 — không có gì để tiếp tục (chưa huỷ / Paddle đã huỷ hẳn) ⇒ 1635. */
    @Test
    void resumeWithoutAPendingCancelOrAfterAHardCancelIs1635() throws Exception {
        Owner o = owner("lc_resume_none");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(12), "sub_pd_rn_" + UUID.randomUUID());
        postBilling(o, "/resume", null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1635));

        // Paddle huỷ NGAY (terminal phía Paddle) — dù còn trong kỳ, không Resume được: phải mua lại.
        String canceled = "evt_" + UUID.randomUUID();
        deliver(subscriptionEvent(canceled, "subscription.canceled", s.getPaddleSubscriptionId(), null, "canceled", null, null));
        awaitUntil("CANCELED", () -> statusOf(s.getId()) == SubscriptionStatus.CANCELED);
        postBilling(o, "/resume", null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1635));
    }

    /** C6 — đang chờ huỷ mà bấm mua ⇒ 1636 (FE hiện "Tiếp tục gói"), không phải 1281 chung chung. */
    @Test
    void checkoutWhileACancelIsPendingPointsToResume1636() throws Exception {
        Owner o = owner("lc_resume_co");
        seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(12), "sub_pd_rc_" + UUID.randomUUID());
        postBilling(o, "/checkout", Map.of("planCode", "STUDIO", "billingInterval", "MONTH", "extraSeats", 0))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1281));
        postBilling(o, "/cancel", null).andExpect(status().isOk());
        postBilling(o, "/checkout", Map.of("planCode", "STUDIO", "billingInterval", "MONTH", "extraSeats", 0))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1636));
    }

    /**
     * N71 (C2–C4, C10) — huỷ HẲN rồi mua lại: Paddle tạo {@code sub_} MỚI mang {@code custom_data.subscriptionId} của bản ghi
     * cũ. Trước C: bản ghi còn giữ id Paddle cũ ⇒ luật N47-2 từ chối ⇒ tiền vào sổ "chưa khớp", tổ chức vẫn khoá.
     */
    @Test
    void afterAHardCancelACheckoutAgainAttachesTheNewPaddleSubscriptionAndIgnoresTheOldOnesLateEvents() throws Exception {
        Owner o = owner("lc_resub");
        String oldPaddle = "sub_pd_old_" + UUID.randomUUID();
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(40), oldPaddle);
        s.setCanceledAt(LocalDateTime.now().minusDays(70));
        subscriptionRepository.save(s);

        MvcResult co = postBilling(o, "/checkout", Map.of("planCode", "AGENCY", "billingInterval", "MONTH", "extraSeats", 0))
                .andExpect(status().isOk()).andReturn();
        assertEquals(s.getId(), objectMapper.readTree(co.getResponse().getContentAsString()).path("data").path("subscriptionId").asString(),
                "một tổ chức vẫn một bản ghi PlanSubscription");
        PlanSubscription detached = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertNull(detached.getPaddleSubscriptionId(), "id Paddle cũ được gỡ khỏi bản ghi");
        assertNull(detached.getCanceledAt(), "lịch huỷ thuộc thuê bao Paddle cũ");
        assertEquals("ctm_test", detached.getPaddleCustomerId(), "customer giữ nguyên");
        assertTrue(eventTypes(s.getId()).contains("gateway_detached"));

        String newPaddle = "sub_pd_new_" + UUID.randomUUID();
        LocalDateTime newEnd = LocalDateTime.now().plusMonths(1);
        String activated = "evt_" + UUID.randomUUID();
        deliver(subscriptionEvent(activated, "subscription.activated", newPaddle, s.getId(), "active", "AGENCY", newEnd));
        String completed = "evt_" + UUID.randomUUID();
        String txn = "txn_resub_" + completed;
        deliver(transactionEvent(completed, "transaction.completed", txn, newPaddle, s.getId(), "AGENCY", "11900", newEnd));
        awaitUntil("ACTIVE trên sub_ mới", () -> statusOf(s.getId()) == SubscriptionStatus.ACTIVE);
        awaitUntil("giao dịch đã xử lý", () -> webhookEventRepository.findById(completed).orElseThrow().getProcessedAt() != null);
        assertEquals(newPaddle, subscriptionRepository.findById(s.getId()).orElseThrow().getPaddleSubscriptionId());
        assertEquals(s.getId(), transactionRepository.findByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, txn)
                .orElseThrow().getSubscriptionId(), "tiền khớp thuê bao, không nằm sổ chưa khớp");
        assertEquals(EntitlementStatus.ACTIVE, entitlementsService.getEntitlements(o.profile.getId()).status());

        // Sự kiện trễ của sub_ CŨ (mang custom_data của chính bản ghi này) không được gắn lại / huỷ thuê bao mới.
        String late = "evt_" + UUID.randomUUID();
        deliver(subscriptionEvent(late, "subscription.canceled", oldPaddle, s.getId(), "canceled", null, null));
        awaitUntil("sự kiện trễ được ack", () -> webhookEventRepository.findById(late).orElseThrow().getProcessedAt() != null);
        PlanSubscription after = subscriptionRepository.findById(s.getId()).orElseThrow();
        assertEquals(SubscriptionStatus.ACTIVE, after.getStatus());
        assertEquals(newPaddle, after.getPaddleSubscriptionId());
        assertNull(after.getCanceledAt());
    }

    /** N73 (C7) — đổi gói khi đang chờ huỷ: tự gỡ lịch huỷ, rồi mới đổi gói. */
    @Test
    void changingPlanWhileACancelIsPendingRevokesTheCancel() throws Exception {
        Owner o = owner("lc_n73");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(12), "sub_pd_n73_" + UUID.randomUUID());
        postBilling(o, "/cancel", null).andExpect(status().isOk());

        postBilling(o, "/change-plan", Map.of("planCode", "AGENCY", "billingInterval", "MONTH", "extraSeats", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canceledAt").isEmpty());
        assertNull(subscriptionRepository.findById(s.getId()).orElseThrow().getCanceledAt());
        List<String> types = eventTypes(s.getId());
        assertTrue(types.contains("cancel_revoked"), types.toString());
        assertTrue(types.contains("plan_upgraded"), types.toString());
    }

    /** C8 — thuê bao không qua Paddle (dùng thử): huỷ ⇒ CANCELED ngay (giữ nguyên); Resume ⇒ về TRIALING như trước. */
    @Test
    void anInternalCancelOfATrialCanBeResumedBackToTrialing() throws Exception {
        Owner o = owner("lc_resume_trial");
        postBilling(o, "/trial", Map.of("planCode", "STUDIO", "billingInterval", "MONTH")).andExpect(status().isOk());
        String subId = subscriptionRepository.findByOwnerProfileId(o.profile.getId()).orElseThrow().getId();
        LocalDateTime trialEnd = subscriptionRepository.findById(subId).orElseThrow().getTrialEndsAt();

        postBilling(o, "/cancel", null).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCELED"));
        postBilling(o, "/resume", null).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("TRIALING"));
        PlanSubscription s = subscriptionRepository.findById(subId).orElseThrow();
        assertNull(s.getCanceledAt());
        assertNull(s.getCurrentPeriodEnd(), "currentPeriodEnd lúc huỷ được gán từ trialEndsAt ⇒ trả về như trước");
        assertEquals(trialEnd, s.getTrialEndsAt());
        assertEquals(EntitlementStatus.ACTIVE, entitlementsService.getEntitlements(o.profile.getId()).status());
        assertEquals(SubscriptionStatus.TRIALING, s.getStatus());

        // Đã qua cuối kỳ (janitor chuyển EXPIRED) ⇒ hết đường Resume.
        postBilling(o, "/cancel", null).andExpect(status().isOk());
        PlanSubscription c = subscriptionRepository.findById(subId).orElseThrow();
        c.setCurrentPeriodEnd(LocalDateTime.now().minusMinutes(1));
        subscriptionRepository.save(c);
        postBilling(o, "/resume", null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1635));
    }

    // =====================================================================================================
    // N80 (SQL_AUDIT_FIX_CHECKLIST D, Q-SQL-1 = (a)) — transaction.* chỉ đổi trạng thái khi mới hơn mọi sự kiện đã áp
    // =====================================================================================================

    /** D3 (1) — {@code payment_failed} của lần thử trước tới SAU {@code completed} cùng giao dịch: không kéo về PAST_DUE. */
    @Test
    void aFailedPaymentArrivingAfterTheCompletedOneOfTheSameTransactionChangesNothing() throws Exception {
        Owner o = owner("lc_n80_late");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20), "sub_pd_n80late_" + UUID.randomUUID());
        LocalDateTime t = LocalDateTime.now().minusHours(1);
        String txn = "txn_n80late_" + UUID.randomUUID();

        deliverTransaction("transaction.completed", txn, s, t.plusMinutes(5));
        deliverTransaction("transaction.payment_failed", txn, s, t);

        assertEquals(SubscriptionStatus.ACTIVE, statusOf(s.getId()), "lần thử hỏng cũ hơn không đè lần trả thành công");
        assertEquals(0, paymentFailedNotices(o), "không gửi thư thất bại cho thuê bao đã trả tiền");
        assertEquals(GatewayTransaction.STATUS_COMPLETED, ledgerStatus(txn));
    }

    /** D3 (2) — trượt thẻ thật ở kỳ gia hạn sau vẫn đẩy PAST_DUE + 1 thư; trả được sau đó thì về ACTIVE. */
    @Test
    void aRealRenewalFailureStillMovesToPastDueAndTheRecoveryReactivates() throws Exception {
        Owner o = owner("lc_n80_renew");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(1), "sub_pd_n80renew_" + UUID.randomUUID());
        LocalDateTime t0 = LocalDateTime.now().minusDays(31);
        String renewal = "txn_n80renew_" + UUID.randomUUID();

        deliverTransaction("transaction.completed", "txn_n80first_" + UUID.randomUUID(), s, t0);
        deliverTransaction("transaction.payment_failed", renewal, s, t0.plusDays(30));
        assertEquals(SubscriptionStatus.PAST_DUE, statusOf(s.getId()));
        assertEquals(1, paymentFailedNotices(o));

        deliverTransaction("transaction.completed", renewal, s, t0.plusDays(30).plusHours(2));
        assertEquals(SubscriptionStatus.ACTIVE, statusOf(s.getId()));
        assertEquals(1, paymentFailedNotices(o));
        assertEquals(GatewayTransaction.STATUS_COMPLETED, ledgerStatus(renewal), "lần thử lại thành công lật dòng sổ FAILED → COMPLETED");
    }

    /** D3 (3) — {@code payment_failed} cũ hơn lượt huỷ không kéo thuê bao đã CANCELED sang PAST_DUE. */
    @Test
    void aFailedPaymentOlderThanTheCancelLeavesTheSubscriptionCanceled() throws Exception {
        Owner o = owner("lc_n80_cancel");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(9), "sub_pd_n80cancel_" + UUID.randomUUID());
        LocalDateTime t = LocalDateTime.now().minusHours(2);

        String canceled = "evt_" + UUID.randomUUID();
        deliver(at(subscriptionEvent(canceled, "subscription.canceled", s.getPaddleSubscriptionId(), null, "canceled", null, null), t.plusHours(1)));
        awaitProcessed(canceled);
        deliverTransaction("transaction.payment_failed", "txn_n80cancel_" + UUID.randomUUID(), s, t);

        assertEquals(SubscriptionStatus.CANCELED, statusOf(s.getId()));
        assertEquals(0, paymentFailedNotices(o));
    }

    /** D3 (4) — {@code subscription.past_due} rồi {@code transaction.payment_failed} của cùng lượt dunning: đúng một thư. */
    @Test
    void pastDueThenPaymentFailedOfTheSameDunningSendsOneNotice() throws Exception {
        Owner o = owner("lc_n80_mail");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(3), "sub_pd_n80mail_" + UUID.randomUUID());
        LocalDateTime t = LocalDateTime.now().minusMinutes(30);

        String pastDue = "evt_" + UUID.randomUUID();
        deliver(at(subscriptionEvent(pastDue, "subscription.past_due", s.getPaddleSubscriptionId(), null, "past_due", null, null), t));
        awaitProcessed(pastDue);
        deliverTransaction("transaction.payment_failed", "txn_n80mail_" + UUID.randomUUID(), s, t.plusSeconds(1));

        assertEquals(SubscriptionStatus.PAST_DUE, statusOf(s.getId()));
        assertEquals(1, paymentFailedNotices(o), "thư chỉ gửi khi trạng thái thật sự chuyển sang PAST_DUE");
    }

    /** D3 (5) — cùng {@code event_id} của {@code payment_failed} giao hai lần: áp một lần, một thư (dedupe N72). */
    @Test
    void theSamePaymentFailedEventDeliveredTwiceAppliesOnceAndSendsOneNotice() throws Exception {
        Owner o = owner("lc_n80_replay");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(5), "sub_pd_n80replay_" + UUID.randomUUID());
        String eventId = "evt_" + UUID.randomUUID();
        String body = at(transactionEvent(eventId, "transaction.payment_failed", "txn_n80replay_" + eventId, s.getPaddleSubscriptionId(),
                null, null, "990000", null), LocalDateTime.now().minusMinutes(5));

        deliver(body);
        deliver(body);
        awaitProcessed(eventId);
        settle();

        assertEquals(SubscriptionStatus.PAST_DUE, statusOf(s.getId()));
        assertEquals(1, paymentFailedNotices(o));
        assertEquals(1, eventTypes(s.getId()).stream().filter("payment_failed"::equals).count());
    }

    /** D3 (6) — sổ tiền một chiều: FAILED rồi COMPLETED cùng {@code txn_} ⇒ COMPLETED; COMPLETED rồi FAILED tới muộn ⇒ vẫn COMPLETED. */
    @Test
    void theLedgerRowOfATransactionOnlyEverMovesFromFailedToCompleted() throws Exception {
        Owner o = owner("lc_n80_ledger");
        PlanSubscription s = seedPaddleSubscription(o, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(15), "sub_pd_n80ledger_" + UUID.randomUUID());
        LocalDateTime t = LocalDateTime.now().minusHours(3);

        String retried = "txn_n80retry_" + UUID.randomUUID();
        deliverTransaction("transaction.payment_failed", retried, s, t);
        deliverTransaction("transaction.completed", retried, s, t.plusHours(1));
        assertEquals(GatewayTransaction.STATUS_COMPLETED, ledgerStatus(retried));

        String paid = "txn_n80paid_" + UUID.randomUUID();
        deliverTransaction("transaction.completed", paid, s, t.plusHours(2));
        deliverTransaction("transaction.payment_failed", paid, s, t.plusMinutes(90));
        assertEquals(GatewayTransaction.STATUS_COMPLETED, ledgerStatus(paid));
        assertEquals(SubscriptionStatus.ACTIVE, statusOf(s.getId()));
    }

    /** Giao một sự kiện {@code transaction.*} đóng dấu {@code occurredAt} và chờ listener xử lý xong. */
    private void deliverTransaction(String type, String txnId, PlanSubscription s, LocalDateTime occurredAt) throws Exception {
        String eventId = "evt_" + UUID.randomUUID();
        deliver(at(transactionEvent(eventId, type, txnId, s.getPaddleSubscriptionId(), null, null, "990000", null), occurredAt));
        awaitProcessed(eventId);
    }

    private void awaitProcessed(String eventId) {
        awaitUntil("xử lý " + eventId, () -> webhookEventRepository.findById(eventId)
                .map(w -> w.getProcessedAt() != null).orElse(false));
    }

    private int paymentFailedNotices(Owner o) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Notification\" WHERE \"userId\" = ? AND type = 'BILLING_PAYMENT_FAILED'",
                Integer.class, o.user.getId());
    }

    private String ledgerStatus(String txnId) {
        return transactionRepository.findByProviderAndProviderTransactionId(FakePaymentGateway.PROVIDER, txnId).orElseThrow().getStatus();
    }

    private void deliver(String body) throws Exception {
        mockMvc.perform(post("/api/v1/webhooks/paddle").content(body).contentType("application/json")
                        .header(WebhookSignatureVerifier.HEADER, fakeGateway.sign(body)))
                .andExpect(status().isOk());
    }

    /** Đặt lại {@code occurred_at} của một body sự kiện (hai helper bên dưới luôn đóng dấu "bây giờ"). */
    private String at(String body, LocalDateTime occurredAt) {
        tools.jackson.databind.node.ObjectNode root = (tools.jackson.databind.node.ObjectNode) objectMapper.readTree(body);
        root.put("occurred_at", iso(occurredAt));
        return objectMapper.writeValueAsString(root);
    }

    // =====================================================================================================
    // fixtures
    // =====================================================================================================

    private record Owner(User user, Profile profile, String bearer) {
    }

    private Owner owner(String tag) {
        User u = newUser(tag, UserRole.USER);
        Profile p = newProfile();
        grant(u, p, ProfileRole.OWNER);
        return new Owner(u, p, bearer(u));
    }

    private User newUser(String tag, UserRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").role(role).sessionVersion(0).build());
    }

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("F17F_" + UUID.randomUUID()).build());
    }

    private void grant(User u, Profile p, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(u.getId()).profileId(p.getId()).role(role).build());
    }

    private String bearer(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    private static String base(Owner o) {
        return "/api/v1/profiles/" + o.profile.getId() + "/billing";
    }

    private PlanSubscription seedSubscription(Profile owner, PlanCode plan, SubscriptionStatus status, LocalDateTime periodEnd) {
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(owner.getId()).planCode(plan).status(status).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(periodEnd == null ? null : periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build());
        memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(owner.getId()).addedAt(LocalDateTime.now()).build());
        return s;
    }

    private SubscriptionStatus statusOf(String subId) {
        return subscriptionRepository.findById(subId).map(PlanSubscription::getStatus).orElse(null);
    }

    private String json(Map<String, ?> body) {
        return objectMapper.writeValueAsString(body);
    }

    private static String iso(LocalDateTime t) {
        return t == null ? null : t.atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    /** Hình dạng theo javadoc {@code PaddleEventPayload} — MỘT chỗ biết JSON của cổng; verify ở C2. */
    private String transactionEvent(String eventId, String type, String txnId, String paddleSubId, String ourSubId,
                                    String planCode, String totalMinor, LocalDateTime periodEnd) {
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("id", txnId);
        data.put("subscription_id", paddleSubId);
        data.put("customer_id", "ctm_test");
        data.put("currency_code", "VND");
        data.put("details", Map.of("totals", Map.of("total", totalMinor)));
        if (periodEnd != null) {
            data.put("billing_period", Map.of("starts_at", iso(periodEnd.minusMonths(1)), "ends_at", iso(periodEnd)));
        }
        Map<String, Object> custom = new java.util.LinkedHashMap<>();
        if (ourSubId != null) {
            custom.put("subscriptionId", ourSubId);
        }
        if (planCode != null) {
            custom.put("planCode", planCode);
        }
        data.put("custom_data", custom);
        return objectMapper.writeValueAsString(Map.of("event_id", eventId, "event_type", type,
                "occurred_at", iso(LocalDateTime.now()), "data", data));
    }

    private String subscriptionEvent(String eventId, String type, String paddleSubId, String ourSubId, String paddleStatus,
                                     String planCode, LocalDateTime periodEnd, String... itemPriceIds) {
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("id", paddleSubId);
        data.put("status", paddleStatus);
        data.put("customer_id", "ctm_test");
        if (periodEnd != null) {
            data.put("current_billing_period", Map.of("starts_at", iso(periodEnd.minusMonths(1)), "ends_at", iso(periodEnd)));
        }
        if ("subscription.canceled".equals(type)) {
            data.put("canceled_at", iso(LocalDateTime.now()));
        }
        Map<String, Object> custom = new java.util.LinkedHashMap<>();
        if (ourSubId != null) {
            custom.put("subscriptionId", ourSubId);
        }
        if (planCode != null) {
            custom.put("planCode", planCode);
        }
        data.put("custom_data", custom);
        if (itemPriceIds != null && itemPriceIds.length > 0) {
            List<Map<String, Object>> items = new java.util.ArrayList<>();
            for (String pair : itemPriceIds) {
                String[] parts = pair.split(":", 2);
                items.add(Map.of("price", Map.of("id", parts[0]), "quantity", Integer.parseInt(parts[1])));
            }
            data.put("items", items);
        }
        return objectMapper.writeValueAsString(Map.of("event_id", eventId, "event_type", type,
                "occurred_at", iso(LocalDateTime.now()), "data", data));
    }

    /** Khuôn {@code ReviewPipelineIntegrationTest.awaitUntil} — listener chạy bất đồng bộ. */
    private static void awaitUntil(String what, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(50);
        }
        throw new AssertionError("Quá 15s mà vẫn chưa xảy ra: " + what);
    }

    private static void settle() {
        sleep(700);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** N82: {@code QuotaService.assert*} chỉ chạy trong transaction của caller ({@code MANDATORY}) — gọi thẳng từ test thì mở một. */
    private void inTx(Runnable call) {
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status -> call.run());
    }
}
