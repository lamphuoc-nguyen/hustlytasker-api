package xyz.hustlytasker.billing.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.billing.config.BillingProperties;
import org.mockito.Mockito;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F17 C2 — ghim HÌNH DẠNG REQUEST mà {@link PaddlePaymentGateway} gửi đi và cách nó đọc envelope trả về, bằng
 * một {@code com.sun.net.httpserver.HttpServer} của JDK đóng vai Paddle (không thêm dependency, không tài
 * khoản Paddle, không ra mạng). Đây KHÔNG thay được lượt sandbox end-to-end của Giai đoạn H — nó chỉ chứng
 * minh rằng những tên trường đã tra ở developer.paddle.com ngày 2026-09-09 thật sự là những tên ta gửi, để
 * một lần đổi tên vô ý về sau ngã ở CI chứ không ngã ở lần thu tiền đầu tiên.
 */
class PaddlePaymentGatewayTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-09T12:00:00Z"), ZoneOffset.UTC);

    private HttpServer server;
    private final List<Recorded> requests = new ArrayList<>();
    private final Map<String, Response> routes = new LinkedHashMap<>();

    private record Recorded(String method, String path, String query, String body, Map<String, String> headers) {
    }

    private record Response(int status, String body) {
    }

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = read(exchange.getRequestBody());
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            exchange.getRequestHeaders().forEach((k, v) -> headers.put(k, v.isEmpty() ? "" : v.get(0)));
            requests.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getQuery(), body, headers));
            Response response = routes.getOrDefault(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath(),
                    new Response(200, "{\"data\":{},\"meta\":{\"request_id\":\"req_stub\"}}"));
            byte[] out = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    // ---- chọn proration mode: ba ràng buộc của Paddle (thuần, không mạng) --------------------------------

    @Test
    void upgradeProratesImmediatelyAndDowngradeDefersToNextBillingPeriod() {
        assertEquals("prorated_immediately", PaddlePaymentGateway.prorationMode("active", false, true));
        assertEquals("prorated_next_billing_period", PaddlePaymentGateway.prorationMode("active", false, false));
    }

    @Test
    void trialingAndPausedOnlyAcceptDoNotBill() {
        assertEquals("do_not_bill", PaddlePaymentGateway.prorationMode("trialing", false, true));
        assertEquals("do_not_bill", PaddlePaymentGateway.prorationMode("paused", false, false));
    }

    @Test
    void scheduledChangeForbidsNextBillingPeriodModes() {
        // Paddle từ chối *_next_billing_period khi thuê bao đã có scheduled_change ⇒ lượt xuống gói phải né.
        assertEquals("do_not_bill", PaddlePaymentGateway.prorationMode("active", true, false));
        // Lên gói vẫn hợp lệ với prorated_immediately kể cả khi có scheduled_change.
        assertEquals("prorated_immediately", PaddlePaymentGateway.prorationMode("active", true, true));
    }

    // ---- checkout ---------------------------------------------------------------------------------------

    @Test
    void createCheckoutSendsCatalogPriceIdsSeatLineAndCustomData() {
        routes.put("GET /customers", new Response(200, "{\"data\":[],\"meta\":{}}"));
        routes.put("POST /customers", new Response(201, "{\"data\":{\"id\":\"ctm_1\"},\"meta\":{}}"));
        routes.put("POST /transactions", new Response(201, """
                {"data":{"id":"txn_1","checkout":{"url":"https://pay.example/checkout?_ptxn=txn_1"}},"meta":{}}"""));

        CheckoutSession session = gateway().createCheckout(spec(PlanCode.AGENCY, BillingInterval.YEAR, 3));

        assertEquals("https://pay.example/checkout?_ptxn=txn_1", session.checkoutUrl());
        assertEquals("txn_1", session.gatewaySessionId());

        Recorded transaction = requestFor("POST", "/transactions");
        JsonNode body = MAPPER.readTree(transaction.body());
        assertEquals("automatic", body.path("collection_mode").asString());
        assertEquals("ctm_1", body.path("customer_id").asString());
        assertEquals("pri_agency_year", body.path("items").get(0).path("price_id").asString());
        assertEquals(1, body.path("items").get(0).path("quantity").asInt());
        // Ghế mua thêm là DÒNG GIÁ RIÊNG với quantity = số ghế, không phải quantity của dòng gói.
        // Q10: và là giá ghế CỦA GÓI ĐÓ — gói Agency ⇒ pri_seat_agency_year, không phải một giá ghế dùng chung.
        assertEquals("pri_seat_agency_year", body.path("items").get(1).path("price_id").asString());
        assertEquals(3, body.path("items").get(1).path("quantity").asInt());
        // custom_data.subscriptionId là khoá khớp webhook — Paddle chép nó sang subscription lúc tạo.
        assertEquals("sub-internal-1", body.path("custom_data").path("subscriptionId").asString());
        assertEquals("AGENCY", body.path("custom_data").path("planCode").asString());
        assertEquals("Bearer test-key", transaction.headers().get("Authorization"));
        assertEquals("1", transaction.headers().get("Paddle-Version"));
    }

    @Test
    void seatLineUsesThePlansOwnSeatPriceNotOneSharedSeatPrice() {
        // Q10 (chốt 2026-09-10). Đây là lỗi mà lượt đầu C2 đã có và không test nào thấy: một cặp
        // SEAT_MONTH/SEAT_YEAR dùng chung cho cả ba gói ⇒ khách Scale mua ghế bị trừ theo giá ghế của
        // gói khác. Bảng giá bán 165k/139k/109k theo gói, nên giá ghế phải đi theo gói.
        routes.put("GET /customers", new Response(200, "{\"data\":[{\"id\":\"ctm_1\"}],\"meta\":{}}"));
        routes.put("POST /transactions", new Response(201, """
                {"data":{"id":"txn_seat","checkout":{"url":"https://pay.example?_ptxn=txn_seat"}},"meta":{}}"""));

        for (PlanCode plan : PlanCode.values()) {
            requests.clear();
            gateway().createCheckout(spec(plan, BillingInterval.MONTH, 2));

            JsonNode body = MAPPER.readTree(requestFor("POST", "/transactions").body());
            String expected = "pri_seat_" + plan.name().toLowerCase() + "_month";
            assertEquals(expected, body.path("items").get(1).path("price_id").asString(),
                    "gói " + plan + " phải dùng đúng dòng giá ghế của nó");
            assertEquals(2, body.path("items").get(1).path("quantity").asInt());
        }
    }

    @Test
    void createCheckoutReusesExistingCustomerInsteadOfCreatingDuplicate() {
        routes.put("GET /customers", new Response(200, "{\"data\":[{\"id\":\"ctm_existing\"}],\"meta\":{}}"));
        routes.put("POST /transactions", new Response(201, """
                {"data":{"id":"txn_2","checkout":{"url":"https://pay.example?_ptxn=txn_2"}},"meta":{}}"""));

        gateway().createCheckout(spec(PlanCode.STUDIO, BillingInterval.MONTH, 0));

        String query = URLDecoder.decode(requestFor("GET", "/customers").query(), StandardCharsets.UTF_8);
        assertTrue(query.contains("email=owner@example.com"), query);
        assertNull(find("POST", "/customers"), "email đã có customer thì KHÔNG được tạo trùng");
        JsonNode body = MAPPER.readTree(requestFor("POST", "/transactions").body());
        assertEquals("ctm_existing", body.path("customer_id").asString());
        assertEquals(1, body.path("items").size(), "extraSeats=0 ⇒ không có dòng ghế");
    }

    @Test
    void createCheckoutFailsLoudlyWhenPaddleReturnsNoCheckoutUrl() {
        // Tài khoản chưa cấu hình default payment link và PADDLE_CHECKOUT_URL trống ⇒ checkout.url null.
        routes.put("GET /customers", new Response(200, "{\"data\":[],\"meta\":{}}"));
        routes.put("POST /customers", new Response(201, "{\"data\":{\"id\":\"ctm_1\"},\"meta\":{}}"));
        routes.put("POST /transactions", new Response(201, "{\"data\":{\"id\":\"txn_3\"},\"meta\":{}}"));

        AppException e = assertThrows(AppException.class,
                () -> gateway().createCheckout(spec(PlanCode.STUDIO, BillingInterval.MONTH, 0)));
        assertEquals(ErrorCode.BILLING_GATEWAY_ERROR, e.getErrorCode());
    }

    // ---- vòng đời --------------------------------------------------------------------------------------

    @Test
    void cancelDefaultsToNextBillingPeriodAndAdminCancelIsImmediate() {
        routes.put("POST /subscriptions/sub_1/cancel", new Response(200, "{\"data\":{},\"meta\":{}}"));

        gateway().cancelSubscription("sub_1", true);
        assertEquals("next_billing_period",
                MAPPER.readTree(requestFor("POST", "/subscriptions/sub_1/cancel").body())
                        .path("effective_from").asString());

        requests.clear();
        gateway().cancelSubscription("sub_1", false);
        assertEquals("immediately",
                MAPPER.readTree(requestFor("POST", "/subscriptions/sub_1/cancel").body())
                        .path("effective_from").asString());
    }

    @Test
    void changePlanReadsCurrentStateThenPatchesFullItemList() {
        routes.put("GET /subscriptions/sub_1", new Response(200, """
                {"data":{"id":"sub_1","status":"active","scheduled_change":null},"meta":{}}"""));
        routes.put("PATCH /subscriptions/sub_1", new Response(200, "{\"data\":{},\"meta\":{}}"));

        gateway().changePlan("sub_1", PlanCode.SCALE, BillingInterval.MONTH, 2, true);

        assertNotNull(find("GET", "/subscriptions/sub_1"), "phải đọc status/scheduled_change trước khi PATCH");
        JsonNode body = MAPPER.readTree(requestFor("PATCH", "/subscriptions/sub_1").body());
        assertEquals("prorated_immediately", body.path("proration_billing_mode").asString());
        assertEquals(2, body.path("items").size(), "phải gửi TRỌN danh sách items, thiếu dòng nào là xoá dòng đó");
        assertEquals("pri_scale_month", body.path("items").get(0).path("price_id").asString());
        assertEquals("pri_seat_scale_month", body.path("items").get(1).path("price_id").asString());
    }

    @Test
    void changePlanOnTrialingSubscriptionUsesDoNotBill() {
        routes.put("GET /subscriptions/sub_1", new Response(200, """
                {"data":{"id":"sub_1","status":"trialing"},"meta":{}}"""));
        routes.put("PATCH /subscriptions/sub_1", new Response(200, "{\"data\":{},\"meta\":{}}"));

        gateway().changePlan("sub_1", PlanCode.SCALE, BillingInterval.MONTH, 0, true);

        assertEquals("do_not_bill", MAPPER.readTree(requestFor("PATCH", "/subscriptions/sub_1").body())
                .path("proration_billing_mode").asString());
    }

    /**
     * N73 (C7) — đổi gói khi Paddle đang giữ lịch huỷ: gỡ lịch huỷ trong CÙNG lượt PATCH ({@code scheduled_change: null}),
     * và chọn proration SAU khi gỡ — xuống gói được {@code prorated_next_billing_period} như thường, không bị ép
     * {@code do_not_bill}. Xác minh trên sandbox ở checklist D2.
     */
    @Test
    void changePlanWhileACancelIsScheduledRevokesItInTheSamePatch() {
        routes.put("GET /subscriptions/sub_1", new Response(200, """
                {"data":{"id":"sub_1","status":"active",
                 "scheduled_change":{"action":"cancel","effective_at":"2026-12-01T00:00:00Z"}},"meta":{}}"""));
        routes.put("PATCH /subscriptions/sub_1", new Response(200, "{\"data\":{},\"meta\":{}}"));

        gateway().changePlan("sub_1", PlanCode.STUDIO, BillingInterval.MONTH, 0, false);

        JsonNode body = MAPPER.readTree(requestFor("PATCH", "/subscriptions/sub_1").body());
        assertTrue(body.has("scheduled_change") && body.path("scheduled_change").isNull(), body.toString());
        assertEquals("prorated_next_billing_period", body.path("proration_billing_mode").asString());
    }

    /** Lịch thay đổi KHÁC huỷ (vd tạm dừng) không bị gỡ — chỉ lịch huỷ mới mất nghĩa khi khách đổi gói. */
    @Test
    void changePlanKeepsAScheduledPause() {
        routes.put("GET /subscriptions/sub_1", new Response(200, """
                {"data":{"id":"sub_1","status":"active",
                 "scheduled_change":{"action":"pause","effective_at":"2026-12-01T00:00:00Z"}},"meta":{}}"""));
        routes.put("PATCH /subscriptions/sub_1", new Response(200, "{\"data\":{},\"meta\":{}}"));

        gateway().changePlan("sub_1", PlanCode.STUDIO, BillingInterval.MONTH, 0, false);

        JsonNode body = MAPPER.readTree(requestFor("PATCH", "/subscriptions/sub_1").body());
        assertFalse(body.has("scheduled_change"), body.toString());
        assertEquals("do_not_bill", body.path("proration_billing_mode").asString());
    }

    /** C5 — Resume = {@code PATCH /subscriptions/{id}} với {@code scheduled_change: null} (xác minh trên sandbox ở D1). */
    @Test
    void resumeRemovesTheScheduledChange() {
        routes.put("PATCH /subscriptions/sub_1", new Response(200, "{\"data\":{},\"meta\":{}}"));

        gateway().resumeSubscription("sub_1");

        JsonNode body = MAPPER.readTree(requestFor("PATCH", "/subscriptions/sub_1").body());
        assertTrue(body.has("scheduled_change") && body.path("scheduled_change").isNull(), body.toString());
        assertEquals(1, body.size(), "chỉ gỡ lịch huỷ, không đụng items/proration");
    }

    // ---- đối soát + portal ------------------------------------------------------------------------------

    @Test
    void fetchSubscriptionMapsSnapshotFieldsAndTreats404AsEmpty() {
        routes.put("GET /subscriptions/sub_1", new Response(200, """
                {"data":{"id":"sub_1","status":"past_due","customer_id":"ctm_1",
                 "current_billing_period":{"starts_at":"2026-09-01T00:00:00Z","ends_at":"2026-10-01T00:00:00Z"},
                 "canceled_at":null},"meta":{}}"""));
        routes.put("GET /subscriptions/sub_missing", new Response(404, """
                {"error":{"type":"request_error","code":"entity_not_found"}}"""));

        GatewaySubscriptionSnapshot snapshot = gateway().fetchSubscription("sub_1").orElseThrow();
        assertEquals("past_due", snapshot.status());
        assertEquals("ctm_1", snapshot.gatewayCustomerId());
        assertEquals(LocalDateTime.of(2026, 10, 1, 0, 0), snapshot.currentPeriodEnd());
        assertNull(snapshot.canceledAt());

        // D8: "cổng không biết id này" là một CÂU TRẢ LỜI cho sweep (log WARN), không phải lỗi cổng.
        assertTrue(gateway().fetchSubscription("sub_missing").isEmpty());
    }

    @Test
    void gatewayErrorsBecomeBillingGatewayError() {
        routes.put("GET /subscriptions/sub_1", new Response(400, """
                {"error":{"type":"request_error","code":"invalid_field","detail":"nope"}}"""));

        AppException e = assertThrows(AppException.class, () -> gateway().fetchSubscription("sub_1"));
        assertEquals(ErrorCode.BILLING_GATEWAY_ERROR, e.getErrorCode());
    }

    @Test
    void customerPortalUrlReadsGeneralOverviewAndSkipsCallWhenNoCustomerId() {
        routes.put("POST /customers/ctm_1/portal-sessions", new Response(201, """
                {"data":{"urls":{"general":{"overview":"https://portal.example/s/abc"}}},"meta":{}}"""));

        assertEquals(Optional.of("https://portal.example/s/abc"), gateway().customerPortalUrl("ctm_1"));

        requests.clear();
        assertTrue(gateway().customerPortalUrl(null).isEmpty());
        assertTrue(requests.isEmpty(), "không có customer id thì không được gọi ra cổng");
    }

    // ---- fetchPrice (đường DUY NHẤT số tiền đi từ Paddle vào DB) -----------------------------------------

    @Test
    void fetchPriceReadsAmountInMajorUnitsAndTheBillingCycle() {
        routes.put("GET /prices/pri_scale_month", new Response(200, """
                {"data":{"id":"pri_scale_month","unit_price":{"amount":"29900","currency_code":"USD"},
                 "billing_cycle":{"interval":"month","frequency":1}},"meta":{}}"""));

        GatewayPrice price = gateway().fetchPrice("pri_scale_month").orElseThrow();

        // 29900 minor units USD = $299.00 — KHÔNG phải 29900. Đây là chỗ một lỗi làm sai giá gấp 100 lần.
        assertEquals(0, new java.math.BigDecimal("299.00").compareTo(price.amount()), price.amount().toString());
        assertEquals("USD", price.currency());
        assertEquals(BillingInterval.MONTH, price.interval());
    }

    @Test
    void fetchPriceIsEmptyForUnknownArchivedOneTimeOrOddCyclePrices() {
        // 404: admin gõ sai id, hoặc price đã archive.
        routes.put("GET /prices/pri_missing", new Response(404, "{\"error\":{\"code\":\"not_found\"}}"));
        assertTrue(gateway().fetchPrice("pri_missing").isEmpty());

        // Giá one-time (không có billing_cycle): gán vào một gói thuê bao là bán gói không bao giờ gia hạn.
        routes.put("GET /prices/pri_onetime", new Response(200, """
                {"data":{"id":"pri_onetime","unit_price":{"amount":"1000","currency_code":"USD"},
                 "billing_cycle":null},"meta":{}}"""));
        assertTrue(gateway().fetchPrice("pri_onetime").isEmpty());

        // Chu kỳ 3 tháng: gán vào ô "tháng" là bán rẻ gấp ba mà không gì khác bắt được.
        routes.put("GET /prices/pri_quarterly", new Response(200, """
                {"data":{"id":"pri_quarterly","unit_price":{"amount":"1000","currency_code":"USD"},
                 "billing_cycle":{"interval":"month","frequency":3}},"meta":{}}"""));
        assertTrue(gateway().fetchPrice("pri_quarterly").isEmpty());

        // Id rỗng không được đi ra mạng.
        requests.clear();
        assertTrue(gateway().fetchPrice("  ").isEmpty());
        assertTrue(requests.isEmpty(), "id rỗng thì không gọi cổng");
    }

    // ---- boot ------------------------------------------------------------------------------------------

    @Test
    void checkoutFailsWithAConfigErrorWhenThePlanHasNoPriceId() {
        // Từ V20 id giá là DỮ LIỆU (bảng Plan), không phải cấu hình boot: gói chưa nối catalog là trạng
        // thái hợp lệ của hệ thống, nên nó không được làm app chết lúc khởi động — nó phải chết ở đúng
        // lượt bán, với mã nói rõ chuyện gì (1284) thay vì một 400 khó đọc từ Paddle.
        Plan unconfigured = Plan.builder().code(PlanCode.SCALE).label("Scale").build();

        AppException e = assertThrows(AppException.class,
                () -> PaddlePaymentGateway.planPriceId(unconfigured, BillingInterval.MONTH, false));
        assertEquals(ErrorCode.BILLING_PLAN_NOT_CONFIGURED, e.getErrorCode());

        // Và cả ô ghế cũng vậy — nối nửa vời (có giá gói, thiếu giá ghế) vẫn là chưa cấu hình.
        Plan seatless = Plan.builder().code(PlanCode.SCALE).label("Scale")
                .paddlePriceIdMonth("pri_scale_month").build();
        assertEquals(ErrorCode.BILLING_PLAN_NOT_CONFIGURED, assertThrows(AppException.class,
                () -> PaddlePaymentGateway.planPriceId(seatless, BillingInterval.MONTH, true)).getErrorCode());
    }

    @Test
    void bootFailsWhenCredentialsMissing() {
        BillingProperties properties = properties();
        properties.getPaddle().setApiKey("");
        PaddlePaymentGateway gateway = new PaddlePaymentGateway(properties, MAPPER, CLOCK, planRepository());

        IllegalStateException e = assertThrows(IllegalStateException.class, gateway::failFastWhenCredentialsMissing);
        assertTrue(e.getMessage().contains("PADDLE_API_KEY"));
    }

    @Test
    void sandboxAndLiveBaseUrlsComeFromEnvironment() {
        BillingProperties.Paddle paddle = new BillingProperties.Paddle();
        assertEquals("https://sandbox-api.paddle.com", paddle.resolvedApiBaseUrl());
        paddle.setEnvironment("live");
        assertEquals("https://api.paddle.com", paddle.resolvedApiBaseUrl());
        paddle.setApiBaseUrl("http://127.0.0.1:1");
        assertEquals("http://127.0.0.1:1", paddle.resolvedApiBaseUrl());
    }

    @Test
    void webhookSignatureIsStillVerifiedByTheRealVerifier() {
        PaddlePaymentGateway gateway = gateway();
        String body = """
                {"event_id":"evt_1","event_type":"subscription.activated","occurred_at":"2026-09-09T12:00:00Z"}""";
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("whsec-test", 300, CLOCK);

        assertTrue(gateway.isWebhookSignatureValid(body, verifier.sign(body, CLOCK.instant().getEpochSecond())));
        assertFalse(gateway.isWebhookSignatureValid(body, "ts=1;h1=deadbeef"));

        GatewayEvent event = gateway.parseEvent(body);
        assertEquals("evt_1", event.id());
        assertEquals("subscription.activated", event.type());
        assertEquals(LocalDateTime.of(2026, 9, 9, 12, 0), event.occurredAt());
    }

    // ---- helper -----------------------------------------------------------------------------------------

    private PaddlePaymentGateway gateway() {
        return new PaddlePaymentGateway(properties(), MAPPER, CLOCK, planRepository());
    }

    /**
     * Id giá nay đọc từ bảng {@code Plan} (V20) chứ không từ env — stub repo trả sẵn ba gói đã nối catalog.
     * Không dùng Mockito ở lớp test này (nó cố ý không có Spring, không mock framework): một implement
     * thủ công của {@code findById} là đủ và đọc được thẳng.
     */
    private PlanRepository planRepository() {
        Map<PlanCode, Plan> plans = new java.util.EnumMap<>(PlanCode.class);
        for (PlanCode code : PlanCode.values()) {
            String lower = code.name().toLowerCase();
            plans.put(code, Plan.builder()
                    .code(code).label(code.name())
                    .paddlePriceIdMonth("pri_" + lower + "_month")
                    .paddlePriceIdYear("pri_" + lower + "_year")
                    .paddleSeatPriceIdMonth("pri_seat_" + lower + "_month")
                    .paddleSeatPriceIdYear("pri_seat_" + lower + "_year")
                    .build());
        }
        PlanRepository repo = Mockito.mock(PlanRepository.class);
        Mockito.when(repo.findById(Mockito.any()))
                .thenAnswer(inv -> Optional.ofNullable(plans.get(inv.getArgument(0))));
        return repo;
    }

    private BillingProperties properties() {
        BillingProperties properties = new BillingProperties();
        BillingProperties.Paddle paddle = properties.getPaddle();
        paddle.setApiKey("test-key");
        paddle.setWebhookSecret("whsec-test");
        paddle.setApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        paddle.setApiTimeoutSeconds(5);
        paddle.setReconciliationTimeoutSeconds(5);
        return properties;
    }

    private static CheckoutSpec spec(PlanCode planCode, BillingInterval interval, int extraSeats) {
        return new CheckoutSpec("sub-internal-1", "profile-1", planCode, interval, extraSeats,
                "owner@example.com", "https://app.example/billing/success", "https://app.example/billing/cancel");
    }

    private Recorded requestFor(String method, String path) {
        Recorded found = find(method, path);
        assertNotNull(found, "không thấy request " + method + " " + path + " trong " + requests);
        return found;
    }

    private Recorded find(String method, String path) {
        return requests.stream()
                .filter(r -> r.method().equals(method) && r.path().equals(path))
                .findFirst().orElse(null);
    }

    private static String read(InputStream in) throws IOException {
        try (in) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
