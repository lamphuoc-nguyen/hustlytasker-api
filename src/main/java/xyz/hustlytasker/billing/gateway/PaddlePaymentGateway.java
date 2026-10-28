package xyz.hustlytasker.billing.gateway;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.webhook.entity.WebhookEvent;

import java.net.URI;
import java.net.http.HttpClient;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * F17 C2 — adapter Paddle THẬT (Paddle Billing, {@code Paddle-Version: 1}). Chạy khi
 * {@code app.billing.mock=false}.
 *
 * <p><b>Mọi tên trường/enum dưới đây đã tra trên developer.paddle.com ngày 2026-09-09</b> (luật của dự án:
 * tra API thật trước khi viết code — bài học Dropbox/Frame.io, P2 lượt 3), không chép từ danh sách phỏng
 * đoán ở D1/D9:
 * <ul>
 *   <li>Base URL {@code https://api.paddle.com} (live) / {@code https://sandbox-api.paddle.com} (sandbox);
 *       {@code Authorization: Bearer <api key>}; envelope trả về là {@code { "data": …, "meta": … }}.</li>
 *   <li>{@code POST /transactions} — {@code items[].price_id} + {@code quantity}, {@code customer_id},
 *       {@code collection_mode: "automatic"}, {@code custom_data}, {@code checkout.url}. Đáp lại
 *       {@code data.checkout.url} = url ta gửi + {@code ?_ptxn=txn_…}.</li>
 *   <li>{@code POST /subscriptions/{id}/cancel} — {@code effective_from}:
 *       {@code next_billing_period} (mặc định) | {@code immediately}.</li>
 *   <li>{@code PATCH /subscriptions/{id}} — gửi TRỌN danh sách {@code items} (bỏ sót dòng nào là XOÁ dòng đó)
 *       + {@code proration_billing_mode}: {@code prorated_immediately} | {@code prorated_next_billing_period}
 *       | {@code full_immediately} | {@code full_next_billing_period} | {@code do_not_bill}.</li>
 *   <li>{@code POST /customers/{id}/portal-sessions} (không cần body) — link ở
 *       {@code data.urls.general.overview}; phiên là tạm thời, KHÔNG được cache.</li>
 * </ul>
 *
 * <p><b>⚠️ D9 lệch với thực tế cổng — đã xác minh, cần chủ dự án quyết (OPEN_ITEMS H24).</b> D9 viết "xuống
 * gói = áp cuối kỳ". Paddle KHÔNG có "đổi gói theo lịch": {@code PATCH /subscriptions} đổi {@code items}
 * <i>ngay lập tức</i>; {@code proration_billing_mode} chỉ hoãn được phần THU TIỀN, không hoãn được quyền. Ở
 * đây ta chọn {@code prorated_next_billing_period} cho lượt xuống gói (không thu thêm bây giờ, chênh lệch
 * tính vào kỳ sau) và ghi nhận rằng <b>quyền tụt ngay</b>. Muốn đúng chữ "áp cuối kỳ" thì phải tự hẹn lịch
 * trong {@code BillingJanitor} và chỉ gọi Paddle vào cuối kỳ — đó là một quyết định, không phải một dòng
 * code, nên C2 không tự ý làm.
 *
 * <p>Ba ràng buộc của Paddle mà {@link #changePlan} phải né (đã xác minh): thuê bao đang {@code trialing}
 * hoặc {@code paused} thì <b>chỉ</b> nhận {@code do_not_bill}; thuê bao đã có {@code scheduled_change} thì
 * không nhận các mode {@code *_next_billing_period}. Vì vậy adapter {@code GET} trạng thái trước khi
 * {@code PATCH} — cái giá là một lượt gọi mạng, đổi lấy việc không ăn 400 đúng lúc người dùng bấm nút.
 *
 * <p>Fail-fast lúc boot nếu thiếu {@code PADDLE_API_KEY}/{@code PADDLE_WEBHOOK_SECRET} hoặc thiếu id giá
 * (khuôn {@code R2StorageImpl} F06). Hai timeout cứng tách đôi (D10 (1)): sweep đối soát dùng
 * {@code reconciliation-timeout-seconds} (ngắn, bỏ lượt không mất gì), các lệnh nằm trong request người dùng
 * dùng {@code api-timeout-seconds}.
 *
 * <p>D7: adapter KHÔNG tự tính tiền. Số tiền nằm ở catalog Paddle; bảng {@code Plan} giữ <b>id</b> của các
 * dòng giá đó (4 cột, {@code V20}) cộng một <b>bản sao</b> số tiền để hiển thị và gate quota.
 *
 * <p><b>Đổi 2026-09-10:</b> id giá chuyển từ 12 biến môi trường {@code PADDLE_PRICE_*} vào bảng {@code Plan}
 * — id giá là dữ liệu vận hành (admin đổi lúc chạy qua {@code PUT /admin/billing/plans/{code}/prices}), không
 * phải cấu hình môi trường (phải deploy mới đổi được). Bản sao số tiền chỉ đi MỘT chiều Paddle → DB (lúc lưu
 * id, và qua webhook {@code price.updated}); không có đường nào ghi tay số tiền, nên hai nơi không còn "phải
 * khớp nhau bằng tay" nữa. {@code BillingJanitor} (c) vẫn đối soát và chỉ log WARN (D8) — nay là lưới an toàn
 * cho ca webhook mất, không phải cho ca người gõ sai.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.billing.mock", havingValue = "false")
public class PaddlePaymentGateway implements PaymentGateway {

    /**
     * Ghế mua thêm là một DÒNG GIÁ riêng ({@code quantity} = số ghế), không phải quantity của dòng gói.
     * <p><b>Một giá ghế cho MỖI GÓI</b> (`Q10`, chốt 2026-09-10): bảng giá bán ghế phụ theo gói — Studio
     * 165.000 / Agency 139.000 / Scale 109.000, gói càng to ghế càng rẻ — nên một id giá phẳng dùng chung
     * cho cả ba gói sẽ tính sai tiền cho hai trong ba. Khoá là {@code SEAT_<PLAN>_<INTERVAL>} ⇒ catalog
     * Paddle có <b>12</b> price, không phải 8. Khách mua ghế SAU khi đã subscribe, qua {@code changePlan}
     * với cùng {@code planCode} và số ghế mới — nên lúc tính tiền luôn biết gói, không có ca "chưa có gói".
     */
    static final String SEAT_PRICE_PREFIX = "SEAT";

    private final BillingProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final WebhookSignatureVerifier verifier;
    private final RestClient api;
    private final RestClient reconciliationApi;
    /** Id giá đọc từ bảng {@code Plan} (V20) — trước 2026-09-10 nằm ở 12 biến môi trường PADDLE_PRICE_*. */
    private final PlanRepository planRepository;

    public PaddlePaymentGateway(BillingProperties properties, ObjectMapper objectMapper, Clock clock,
                                PlanRepository planRepository) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.planRepository = planRepository;
        BillingProperties.Paddle p = properties.getPaddle();
        this.verifier = new WebhookSignatureVerifier(p.getWebhookSecret(), p.getWebhookToleranceSeconds(), clock);
        this.api = restClient(p, p.getApiTimeoutSeconds());
        this.reconciliationApi = restClient(p, p.getReconciliationTimeoutSeconds());
    }

    /**
     * {@code JdkClientHttpRequestFactory} chứ KHÔNG phải {@code SimpleClientHttpRequestFactory}: cái sau chạy
     * trên {@code HttpURLConnection}, và {@code HttpURLConnection.setRequestMethod} không biết {@code PATCH}
     * ⇒ {@link #changePlan} ném {@code ProtocolException} ngay ở lượt gọi đầu tiên. Đã ăn đúng lỗi đó ở test.
     */
    private static RestClient restClient(BillingProperties.Paddle p, int timeoutSeconds) {
        Duration timeout = Duration.ofSeconds(timeoutSeconds);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        return RestClient.builder()
                .baseUrl(p.resolvedApiBaseUrl())
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + p.getApiKey())
                .defaultHeader("Paddle-Version", BillingProperties.Paddle.API_VERSION)
                .build();
    }

    @PostConstruct
    void failFastWhenCredentialsMissing() {
        BillingProperties.Paddle p = properties.getPaddle();
        if (blank(p.getApiKey()) || blank(p.getWebhookSecret())) {
            throw new IllegalStateException("F17: app.billing.mock=false nhưng PADDLE_API_KEY / "
                    + "PADDLE_WEBHOOK_SECRET trống. Đặt cả hai, hoặc BILLING_MOCK=true.");
        }
        // Id giá KHÔNG còn được soát ở đây: từ V20 chúng nằm trong bảng Plan và admin đổi được lúc chạy,
        // nên "thiếu id giá" là trạng thái dữ liệu hợp lệ (gói chưa nối catalog) chứ không phải lỗi boot.
        // Nó chết ở đúng chỗ có ngữ cảnh: checkout/đổi gói ném BILLING_PLAN_NOT_CONFIGURED.

        log.info("F17: PaddlePaymentGateway ({}) — provider={} tại {}, timeout api={}s / đối soát={}s.",
                p.getEnvironment(), WebhookEvent.PROVIDER_PADDLE, p.resolvedApiBaseUrl(),
                p.getApiTimeoutSeconds(), p.getReconciliationTimeoutSeconds());
    }

    @Override
    public String providerName() {
        return WebhookEvent.PROVIDER_PADDLE;
    }

    // ---- checkout ---------------------------------------------------------------------------------------

    @Override
    public CheckoutSession createCheckout(CheckoutSpec spec) {
        BillingProperties.Paddle p = properties.getPaddle();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", itemsFor(spec.planCode(), spec.interval(), spec.extraSeats()));
        body.put("collection_mode", "automatic");
        // custom_data đi theo transaction VÀ được Paddle chép sang subscription lúc tạo (đã xác minh) — đó là
        // lý do webhook subscription.* khớp được đúng thuê bao mà không phải tin vào email.
        body.put("custom_data", customData(spec.subscriptionId(), spec.ownerProfileId(), spec.planCode()));
        if (!blank(p.getCheckoutUrl())) {
            body.put("checkout", Map.of("url", p.getCheckoutUrl()));
        }
        findOrCreateCustomer(spec).ifPresent(id -> body.put("customer_id", id));

        JsonNode data = data(post(api, "/transactions", body, "createCheckout"));
        String transactionId = text(data, "id");
        String checkoutUrl = text(data.path("checkout"), "url");
        if (blank(transactionId) || blank(checkoutUrl)) {
            // checkout.url null = tài khoản Paddle chưa có "default payment link" và PADDLE_CHECKOUT_URL trống.
            // Lỗi CẤU HÌNH, không phải lỗi mạng — nói thẳng trong log thay vì để "gateway error" chung chung.
            log.error("F17 C2: Paddle tạo transaction {} nhưng không trả checkout.url — đặt PADDLE_CHECKOUT_URL "
                    + "VÀ cấu hình default payment link trong dashboard Paddle (bắt buộc ở cấp tài khoản, "
                    + "đo 2026-09-10 — thiếu nó thì POST /transactions ăn 400 chứ không tới được đây).", transactionId);
            throw new AppException(ErrorCode.BILLING_GATEWAY_ERROR);
        }
        return new CheckoutSession(checkoutUrl, transactionId);
    }

    /**
     * Tra customer theo email TRƯỚC, tạo mới nếu chưa có. Không tạo thẳng: Paddle từ chối email trùng, và một
     * lượt {@code GET} rẻ hơn là đoán mã lỗi của lượt 409. Email trống ⇒ {@code empty}, để Paddle Checkout hỏi.
     */
    private Optional<String> findOrCreateCustomer(CheckoutSpec spec) {
        if (blank(spec.customerEmail())) {
            return Optional.empty();
        }
        JsonNode existing = data(get(api, uri -> uri.path("/customers")
                .queryParam("email", spec.customerEmail())
                .queryParam("per_page", 1)
                .build(), "findCustomer"));
        if (existing.isArray() && !existing.isEmpty()) {
            return Optional.ofNullable(text(existing.get(0), "id"));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", spec.customerEmail());
        body.put("custom_data", customData(spec.subscriptionId(), spec.ownerProfileId(), spec.planCode()));
        return Optional.ofNullable(text(data(post(api, "/customers", body, "createCustomer")), "id"));
    }

    // ---- webhook ----------------------------------------------------------------------------------------

    @Override
    public boolean isWebhookSignatureValid(String rawBody, String signatureHeader) {
        return verifier.isValid(rawBody, signatureHeader);
    }

    @Override
    public GatewayEvent parseEvent(String rawBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (RuntimeException e) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        // Paddle Billing: { "event_id": "evt_…", "event_type": "subscription.activated", "occurred_at": "…Z", "data": {…} }
        String id = text(root, "event_id");
        String type = text(root, "event_type");
        if (id == null || type == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        String occurred = text(root, "occurred_at");
        LocalDateTime occurredAt = occurred == null ? LocalDateTime.now(clock)
                : OffsetDateTime.parse(occurred).atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        return new GatewayEvent(id, type, occurredAt);
    }

    // ---- vòng đời thuê bao ------------------------------------------------------------------------------

    @Override
    public void cancelSubscription(String gatewaySubscriptionId, boolean atPeriodEnd) {
        // effective_from: "next_billing_period" (mặc định của Paddle) giữ status=active + scheduled_change
        // {action:"cancel"} cho tới hết kỳ; "immediately" chuyển thẳng sang canceled. D9: mặc định là cuối kỳ.
        post(api, "/subscriptions/" + gatewaySubscriptionId + "/cancel",
                Map.of("effective_from", atPeriodEnd ? "next_billing_period" : "immediately"),
                "cancelSubscription");
    }

    /**
     * C5 — gỡ lịch huỷ bằng {@code PATCH /subscriptions/{id}} chỉ mang {@code scheduled_change: null} (tài liệu Paddle: "set
     * to null to remove a scheduled change"). ⚠️ Chưa chạy trên sandbox — checklist D1 xác minh, kể cả Paddle phát
     * {@code subscription.updated} với {@code scheduled_change: null} sau đó.
     */
    @Override
    public void resumeSubscription(String gatewaySubscriptionId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scheduled_change", null);
        patch(api, "/subscriptions/" + gatewaySubscriptionId, body, "resumeSubscription");
    }

    @Override
    public void changePlan(String gatewaySubscriptionId, PlanCode planCode, BillingInterval interval,
                           int extraSeats, boolean prorateImmediately) {
        JsonNode current = data(get(api, uri -> uri.path("/subscriptions/" + gatewaySubscriptionId).build(),
                "changePlan.read"));
        JsonNode scheduled = current.path("scheduled_change");
        boolean hasScheduledChange = !scheduled.isMissingNode() && !scheduled.isNull();

        Map<String, Object> body = new LinkedHashMap<>();
        // "Gửi TRỌN danh sách items — bỏ sót dòng nào là xoá dòng đó khỏi thuê bao" (tài liệu Paddle).
        body.put("items", itemsFor(planCode, interval, extraSeats));
        if (hasScheduledChange && "cancel".equals(text(scheduled, "action"))) {
            // N73 (C7): đổi gói khi đang chờ huỷ ⇒ gỡ lịch huỷ trong CÙNG lượt PATCH, rồi tính proration như thuê bao không có
            // lịch (ràng buộc "*_next_billing_period bị cấm khi có scheduled_change" không còn áp). Xác minh ở checklist D2.
            body.put("scheduled_change", null);
            hasScheduledChange = false;
        }
        body.put("proration_billing_mode",
                prorationMode(text(current, "status"), hasScheduledChange, prorateImmediately));
        patch(api, "/subscriptions/" + gatewaySubscriptionId, body, "changePlan");
    }

    /**
     * Ràng buộc của Paddle, đã xác minh 2026-09-09: {@code trialing}/{@code paused} chỉ nhận
     * {@code do_not_bill}; thuê bao đã có {@code scheduled_change} thì không nhận {@code *_next_billing_period}.
     */
    static String prorationMode(String status, boolean hasScheduledChange, boolean prorateImmediately) {
        if ("trialing".equals(status) || "paused".equals(status)) {
            return "do_not_bill";
        }
        if (prorateImmediately) {
            return "prorated_immediately";
        }
        return hasScheduledChange ? "do_not_bill" : "prorated_next_billing_period";
    }

    @Override
    public Optional<GatewaySubscriptionSnapshot> fetchSubscription(String gatewaySubscriptionId) {
        JsonNode data;
        try {
            data = data(get(reconciliationApi,
                    uri -> uri.path("/subscriptions/" + gatewaySubscriptionId).build(), "fetchSubscription"));
        } catch (HttpClientErrorException.NotFound e) {
            // Cổng không biết id này. D8: sweep log WARN, KHÔNG tự sửa — nên empty là câu trả lời, không phải lỗi.
            return Optional.empty();
        }
        JsonNode period = data.path("current_billing_period");
        return Optional.of(new GatewaySubscriptionSnapshot(
                text(data, "id"),
                text(data, "customer_id"),
                text(data, "status"),
                time(period, "ends_at"),
                time(data, "canceled_at")));
    }

    @Override
    public Optional<String> customerPortalUrl(String gatewayCustomerId) {
        if (blank(gatewayCustomerId)) {
            return Optional.empty();
        }
        // Phiên portal là TẠM THỜI và không được cache (tài liệu Paddle) — tạo mới mỗi lần hỏi.
        JsonNode data = data(post(api, "/customers/" + gatewayCustomerId + "/portal-sessions",
                Map.of(), "customerPortalUrl"));
        return Optional.ofNullable(text(data.path("urls").path("general"), "overview"));
    }

    // ---- HTTP -------------------------------------------------------------------------------------------

    private String post(RestClient client, String path, Map<String, Object> body, String operation) {
        return call(operation, () -> client.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(body))
                .retrieve()
                .body(String.class));
    }

    private String patch(RestClient client, String path, Map<String, Object> body, String operation) {
        return call(operation, () -> client.patch()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(body))
                .retrieve()
                .body(String.class));
    }

    private String get(RestClient client, Function<UriBuilder, URI> uri, String operation) {
        return call(operation, () -> client.get().uri(uri).retrieve().body(String.class));
    }

    /**
     * Một chỗ duy nhất dịch lỗi cổng sang {@code BILLING_GATEWAY_ERROR}, và là chỗ duy nhất in nguyên văn
     * body lỗi của Paddle (kèm {@code meta.request_id} — Paddle support hỏi đúng con số đó khi mở ticket).
     * {@link HttpClientErrorException.NotFound} được ném tiếp để {@link #fetchSubscription} phân biệt được
     * "cổng không biết id này" với "cổng hỏng".
     */
    private String call(String operation, Supplier<String> request) {
        try {
            return request.get();
        } catch (HttpClientErrorException.NotFound e) {
            throw e;
        } catch (HttpClientErrorException e) {
            log.error("F17 C2: Paddle từ chối {} — {} {}", operation, e.getStatusCode(),
                    e.getResponseBodyAsString(), e);
            throw new AppException(ErrorCode.BILLING_GATEWAY_ERROR);
        } catch (RuntimeException e) {
            log.error("F17 C2: gọi Paddle {} hỏng", operation, e);
            throw new AppException(ErrorCode.BILLING_GATEWAY_ERROR);
        }
    }

    /**
     * {@code GET /prices/{id}} — đường DUY NHẤT số tiền đi từ Paddle vào bảng {@code Plan}.
     *
     * <p>{@code empty} có ba nghĩa và cả ba đều là "đừng lưu id này": Paddle không có id đó (404), dòng giá
     * không phải giá định kỳ ({@code billing_cycle} rỗng — đó là giá one-time), hoặc chu kỳ không phải
     * đúng 1 tháng/1 năm (vd {@code frequency = 3} = hàng quý — gán vào ô "tháng" là bán rẻ gấp ba).
     * Mỗi ca đều log rõ lý do, vì người đọc log là admin vừa gõ id vào form.
     */
    @Override
    public Optional<GatewayPrice> fetchPrice(String priceId) {
        if (blank(priceId)) {
            return Optional.empty();
        }
        JsonNode data;
        try {
            data = data(get(api, uri -> uri.path("/prices/" + priceId).build(), "fetchPrice"));
        } catch (HttpClientErrorException.NotFound e) {
            log.warn("F17: Paddle không có price {} — admin gõ sai id, hoặc price đã bị archive", priceId);
            return Optional.empty();
        }
        JsonNode unitPrice = data.path("unit_price");
        String currency = unitPrice.path("currency_code").asString(null);
        BigDecimal amount = PaddleEventPayload.toMajorUnits(unitPrice.path("amount").asString(null), currency);

        JsonNode cycle = data.path("billing_cycle");
        if (cycle.isMissingNode() || cycle.isNull()) {
            log.warn("F17: price {} không có billing_cycle (giá one-time) — không dùng cho thuê bao được", priceId);
            return Optional.empty();
        }
        int frequency = cycle.path("frequency").asInt(0);
        String unit = cycle.path("interval").asString("");
        BillingInterval interval = frequency == 1 && "month".equals(unit) ? BillingInterval.MONTH
                : frequency == 1 && "year".equals(unit) ? BillingInterval.YEAR
                : null;
        if (interval == null) {
            log.warn("F17: price {} có chu kỳ {} {} — chỉ nhận đúng 1 month hoặc 1 year", priceId, frequency, unit);
            return Optional.empty();
        }
        return Optional.of(new GatewayPrice(priceId, amount, currency, interval));
    }

    // ---- helper -----------------------------------------------------------------------------------------

    /** Envelope Paddle: {@code { "data": …, "meta": { "request_id": … } }}. */
    private JsonNode data(String rawBody) {
        if (blank(rawBody)) {
            return objectMapper.createObjectNode();
        }
        return objectMapper.readTree(rawBody).path("data");
    }

    private List<Map<String, Object>> itemsFor(PlanCode planCode, BillingInterval interval, int extraSeats) {
        Plan plan = planRepository.findById(planCode)
                .orElseThrow(() -> new AppException(ErrorCode.BILLING_PLAN_NOT_CONFIGURED));
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(Map.of("price_id", planPriceId(plan, interval, false), "quantity", 1));
        if (extraSeats > 0) {
            items.add(Map.of("price_id", planPriceId(plan, interval, true), "quantity", extraSeats));
        }
        return items;
    }

    /**
     * Id giá của gói, đọc từ bảng {@code Plan} (V20 — trước đó là env {@code PADDLE_PRICE_*}).
     * Chưa cấu hình ⇒ {@code BILLING_PLAN_NOT_CONFIGURED} chứ KHÔNG đi ra Paddle với id rỗng: một 409 nói
     * đúng chuyện gì xảy ra vẫn tốt hơn một 400 của Paddle mà người đọc log phải tự đoán.
     */
    static String planPriceId(Plan plan, BillingInterval interval, boolean seat) {
        String id = seat
                ? (interval == BillingInterval.YEAR ? plan.getPaddleSeatPriceIdYear() : plan.getPaddleSeatPriceIdMonth())
                : (interval == BillingInterval.YEAR ? plan.getPaddlePriceIdYear() : plan.getPaddlePriceIdMonth());
        if (id == null || id.isBlank()) {
            log.error("F17: gói {} chưa có id giá {}{} — admin phải cấu hình ở PUT /admin/billing/plans/{}/prices",
                    plan.getCode(), seat ? "ghế " : "", interval, plan.getCode());
            throw new AppException(ErrorCode.BILLING_PLAN_NOT_CONFIGURED);
        }
        return id;
    }

    private static Map<String, Object> customData(String subscriptionId, String ownerProfileId, PlanCode planCode) {
        Map<String, Object> custom = new HashMap<>();
        custom.put("subscriptionId", subscriptionId);
        custom.put("profileId", ownerProfileId);
        custom.put("planCode", planCode == null ? null : planCode.name());
        return custom;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String text(JsonNode node, String field) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static LocalDateTime time(JsonNode node, String field) {
        String s = text(node, field);
        return s == null ? null : OffsetDateTime.parse(s).atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
