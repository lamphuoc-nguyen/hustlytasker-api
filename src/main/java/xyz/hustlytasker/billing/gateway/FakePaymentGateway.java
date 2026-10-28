package xyz.hustlytasker.billing.gateway;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * F17 C1 — adapter GIẢ, khuôn {@code FakeMuxService}/{@code REVIEW_MOCK} của F06. Chạy khi
 * {@code app.billing.mock=true} (MẶC ĐỊNH — xem {@link BillingProperties#isMock()}): suốt giai đoạn chờ Paddle
 * duyệt tài khoản, mọi môi trường kể cả CI đi qua đây, nên nó phải mô phỏng được <b>cả đường xấu</b>:
 * <ul>
 *   <li><b>Chữ ký</b> — xác minh THẬT bằng {@link WebhookSignatureVerifier} với secret cố định
 *       {@link #WEBHOOK_SECRET} và đúng định dạng Paddle. Test dựng header sai/hết hạn/thiếu phải ăn 401 y
 *       hệt cổng thật; "fake" ở đây là secret, không phải là bỏ qua bước kiểm.</li>
 *   <li><b>Webhook trùng / trễ / lộn thứ tự</b> — không cần fake làm gì: test POST thẳng vào
 *       {@code /api/v1/webhooks/paddle} với body tự dựng ({@link #sign} cho header), và sổ
 *       {@code WebhookEvent} + CAS {@code markProcessed} chịu trách nhiệm.</li>
 *   <li><b>Đối soát D8</b> — {@link #fetchSubscription} đọc từ bảng trong bộ nhớ mà test có thể chỉnh
 *       ({@link #putSubscription}) để dựng ca "Paddle nói khác DB".</li>
 * </ul>
 *
 * <p>Checkout giả trả URL {@code fake://checkout/<sessionId>} — không trang nào phục vụ URL đó; luồng "người
 * dùng quay về từ cổng" là §3.4 và cố ý KHÔNG được tin, nên không cần mô phỏng.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.billing.mock", havingValue = "true", matchIfMissing = true)
public class FakePaymentGateway implements PaymentGateway {

    public static final String PROVIDER = "fake";
    public static final String WEBHOOK_SECRET = "fake-webhook-secret";

    private final WebhookSignatureVerifier verifier;
    private final boolean webhooksEnabled;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Map<String, GatewaySubscriptionSnapshot> subscriptions = new ConcurrentHashMap<>();
    private final Map<String, GatewayPrice> prices = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, CheckoutSpec> sessions = new ConcurrentHashMap<>();

    public FakePaymentGateway(BillingProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.verifier = new WebhookSignatureVerifier(WEBHOOK_SECRET,
                properties.getPaddle().getWebhookToleranceSeconds(), clock);
        this.webhooksEnabled = properties.isFakeWebhooksEnabled();
        this.objectMapper = objectMapper;
        this.clock = clock;
        log.warn("F17: app.billing.mock=true — FakePaymentGateway đang chạy, KHÔNG có tiền thật đi qua đây.");
        if (!webhooksEnabled) {
            log.error("F17: app.billing.fake-webhooks-enabled=false — FakePaymentGateway TỪ CHỐI mọi webhook. Không thuê "
                    + "bao nào được kích hoạt cho tới khi đặt BILLING_MOCK=false cùng PADDLE_*.");
        }
    }

    @Override
    public String providerName() {
        return PROVIDER;
    }

    @Override
    public CheckoutSession createCheckout(CheckoutSpec spec) {
        String sessionId = "fake_txn_" + UUID.randomUUID();
        sessions.put(sessionId, spec);
        return new CheckoutSession("fake://checkout/" + sessionId, sessionId);
    }

    @Override
    public boolean isWebhookSignatureValid(String rawBody, String signatureHeader) {
        // Chặn TRƯỚC verifier: ở prod, một chữ ký ĐÚNG với secret hằng số chính là thứ phải từ chối
        // (xem BillingProperties#isFakeWebhooksEnabled).
        return webhooksEnabled && verifier.isValid(rawBody, signatureHeader);
    }

    /** Test dùng để dựng header hợp lệ cho một body; ký lúc "bây giờ" theo {@code Clock} của app. */
    public String sign(String rawBody) {
        return verifier.sign(rawBody, clock.instant().getEpochSecond());
    }

    @Override
    public GatewayEvent parseEvent(String rawBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (RuntimeException e) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        String id = text(root, "event_id");
        String type = text(root, "event_type");
        if (id == null || type == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        String occurred = text(root, "occurred_at");
        LocalDateTime occurredAt = occurred == null ? LocalDateTime.now(clock)
                : java.time.OffsetDateTime.parse(occurred).atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        return new GatewayEvent(id, type, occurredAt);
    }

    @Override
    public void cancelSubscription(String gatewaySubscriptionId, boolean atPeriodEnd) {
        subscriptions.computeIfPresent(gatewaySubscriptionId, (id, s) -> new GatewaySubscriptionSnapshot(
                id, s.gatewayCustomerId(), atPeriodEnd ? s.status() : "canceled", s.currentPeriodEnd(),
                LocalDateTime.now(clock)));
    }

    /**
     * C9 — no-op + log, cùng khuôn {@link #changePlan}: ở bản giả id do bên gửi webhook bịa ra. Bên gọi (e2e/test) đóng vai
     * Paddle và tự phát {@code subscription.updated} với {@code scheduled_change: null} nếu muốn mô phỏng xác nhận.
     */
    @Override
    public void resumeSubscription(String gatewaySubscriptionId) {
        log.info("F17 fake: resumeSubscription {} (gỡ lịch huỷ)", gatewaySubscriptionId);
    }

    @Override
    public void changePlan(String gatewaySubscriptionId, PlanCode planCode, BillingInterval interval,
                           int extraSeats, boolean prorateImmediately) {
        // Không đòi id có trong bảng giả, cùng khuôn cancelSubscription: ở bản giả, id Paddle do chính bên gửi webhook bịa
        // ra, nên "chưa nạp" là ca THƯỜNG chứ không phải lỗi cổng. Đòi nạp trước ⇒ mọi lượt đổi gói chạy qua HTTP (e2e,
        // chạy tay ở local) đều ăn 1283, và H24 (xuống gói giữ quyền tới cuối kỳ) không đi được tới đâu ngoài test Java.
        log.info("F17 fake: changePlan {} -> {} {} extraSeats={} prorateImmediately={}",
                gatewaySubscriptionId, planCode, interval, extraSeats, prorateImmediately);
    }

    @Override
    public Optional<GatewaySubscriptionSnapshot> fetchSubscription(String gatewaySubscriptionId) {
        return Optional.ofNullable(subscriptions.get(gatewaySubscriptionId));
    }

    @Override
    public Optional<String> customerPortalUrl(String gatewayCustomerId) {
        return Optional.of("fake://portal/" + gatewayCustomerId);
    }

    /**
     * Giá "cổng nói gì" trong bản giả. Mặc định suy ra từ chính id để test/local không phải seed gì:
     * id chứa {@code _year} ⇒ chu kỳ NĂM, còn lại là THÁNG; số tiền mặc định 0 vì bản giả không có
     * catalog thật — test nào cần số cụ thể thì {@link #putPrice} đặt vào.
     *
     * <p>Id rỗng ⇒ {@code empty}, cùng nghĩa với "cổng không có dòng giá này" ở bản thật.
     */
    @Override
    public Optional<GatewayPrice> fetchPrice(String priceId) {
        if (priceId == null || priceId.isBlank()) {
            return Optional.empty();
        }
        GatewayPrice seeded = prices.get(priceId);
        if (seeded != null) {
            return Optional.of(seeded);
        }
        BillingInterval interval = priceId.toLowerCase().contains("_year")
                ? BillingInterval.YEAR : BillingInterval.MONTH;
        return Optional.of(new GatewayPrice(priceId, BigDecimal.ZERO, "USD", interval));
    }

    /** Test dựng ca cấu hình giá: đặt "cổng nói gì" về một dòng giá. */
    public void putPrice(GatewayPrice price) {
        prices.put(price.priceId(), price);
    }

    /** Test dựng ca đối soát: đặt "Paddle nói gì" về một subscription. */
    public void putSubscription(GatewaySubscriptionSnapshot snapshot) {
        subscriptions.put(snapshot.gatewaySubscriptionId(), snapshot);
    }

    public Optional<CheckoutSpec> sessionSpec(String sessionId) {
        return Optional.ofNullable(sessions.get(sessionId));
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
