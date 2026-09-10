package xyz.hustlytasker.billing.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.billing.config.BillingProperties;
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
        assertEquals("pri_seat_year", body.path("items").get(1).path("price_id").asString());
        assertEquals(3, body.path("items").get(1).path("quantity").asInt());
        // custom_data.subscriptionId là khoá khớp webhook — Paddle chép nó sang subscription lúc tạo.
        assertEquals("sub-internal-1", body.path("custom_data").path("subscriptionId").asString());
        assertEquals("AGENCY", body.path("custom_data").path("planCode").asString());
        assertEquals("Bearer test-key", transaction.headers().get("Authorization"));
        assertEquals("1", transaction.headers().get("Paddle-Version"));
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
        assertEquals("pri_seat_month", body.path("items").get(1).path("price_id").asString());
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

    // ---- boot ------------------------------------------------------------------------------------------

    @Test
    void bootFailsWhenAPriceIdIsMissing() {
        BillingProperties properties = properties();
        properties.getPaddle().getPriceIds().remove("SEAT_YEAR");
        PaddlePaymentGateway gateway = new PaddlePaymentGateway(properties, MAPPER, CLOCK);

        IllegalStateException e = assertThrows(IllegalStateException.class, gateway::failFastWhenCredentialsMissing);
        assertTrue(e.getMessage().contains("SEAT_YEAR"));
    }

    @Test
    void bootFailsWhenCredentialsMissing() {
        BillingProperties properties = properties();
        properties.getPaddle().setApiKey("");
        PaddlePaymentGateway gateway = new PaddlePaymentGateway(properties, MAPPER, CLOCK);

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
        return new PaddlePaymentGateway(properties(), MAPPER, CLOCK);
    }

    private BillingProperties properties() {
        BillingProperties properties = new BillingProperties();
        BillingProperties.Paddle paddle = properties.getPaddle();
        paddle.setApiKey("test-key");
        paddle.setWebhookSecret("whsec-test");
        paddle.setApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        paddle.setApiTimeoutSeconds(5);
        paddle.setReconciliationTimeoutSeconds(5);
        paddle.getPriceIds().putAll(Map.of(
                "STUDIO_MONTH", "pri_studio_month", "STUDIO_YEAR", "pri_studio_year",
                "AGENCY_MONTH", "pri_agency_month", "AGENCY_YEAR", "pri_agency_year",
                "SCALE_MONTH", "pri_scale_month", "SCALE_YEAR", "pri_scale_year",
                "SEAT_MONTH", "pri_seat_month", "SEAT_YEAR", "pri_seat_year"));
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
