package xyz.hustlytasker.billing.gateway;

import jakarta.annotation.PostConstruct;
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
import xyz.hustlytasker.webhook.entity.WebhookEvent;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * F17 C2 — adapter Paddle THẬT. Chạy khi {@code app.billing.mock=false}. <b>Trạng thái 2026-09-09: phần
 * webhook (xác minh chữ ký + parse) đã có; phần gọi API Paddle (checkout, cancel, đổi gói, đối soát) CHƯA
 * cài</b> — đúng kế hoạch: C2 chờ tài khoản Paddle được duyệt, và luật của dự án là <i>tra API thật trước
 * khi viết code</i> (bài học Dropbox/Frame.io, P2 lượt 3), không viết HTTP client theo trí nhớ rồi hỏng thầm.
 *
 * <p>Fail-fast lúc boot nếu thiếu {@code PADDLE_API_KEY}/{@code PADDLE_WEBHOOK_SECRET} (khuôn
 * {@code R2StorageImpl} F06): production không được chạy với cổng thật mà không có credential. Các method API
 * ném {@code BILLING_GATEWAY_ERROR} kèm log ERROR có chữ "C2 chưa cài" — một lần gọi tới đây trên môi trường
 * thật là một lỗi cấu hình (bật {@code mock=false} quá sớm), không phải lỗi mạng.
 *
 * <p>Việc của C2, theo thứ tự: (1) verify định dạng {@code Paddle-Signature} và tên sự kiện trên
 * developer.paddle.com; (2) {@code POST /transactions} tạo checkout với {@code custom_data.subscriptionId};
 * (3) {@code GET /subscriptions/{id}}; (4) {@code POST /subscriptions/{id}/cancel} với
 * {@code effective_from = next_billing_period | immediately}; (5) {@code PATCH /subscriptions/{id}} với
 * {@code proration_billing_mode}; (6) customer portal session. Mỗi lệnh gọi mạng có timeout cứng (D10).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.billing.mock", havingValue = "false")
public class PaddlePaymentGateway implements PaymentGateway {

    private final BillingProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final WebhookSignatureVerifier verifier;

    public PaddlePaymentGateway(BillingProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.verifier = new WebhookSignatureVerifier(properties.getPaddle().getWebhookSecret(),
                properties.getPaddle().getWebhookToleranceSeconds(), clock);
    }

    @PostConstruct
    void failFastWhenCredentialsMissing() {
        BillingProperties.Paddle p = properties.getPaddle();
        if (p.getApiKey() == null || p.getApiKey().isBlank()
                || p.getWebhookSecret() == null || p.getWebhookSecret().isBlank()) {
            throw new IllegalStateException("F17: app.billing.mock=false nhưng PADDLE_API_KEY / "
                    + "PADDLE_WEBHOOK_SECRET trống. Đặt cả hai, hoặc BILLING_MOCK=true.");
        }
        log.info("F17: PaddlePaymentGateway ({}) — webhook sẵn sàng; API checkout/cancel/đổi gói là C2, chưa cài.",
                p.getEnvironment());
    }

    @Override
    public String providerName() {
        return WebhookEvent.PROVIDER_PADDLE;
    }

    @Override
    public CheckoutSession createCheckout(CheckoutSpec spec) {
        throw notImplemented("createCheckout");
    }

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

    @Override
    public void cancelSubscription(String gatewaySubscriptionId, boolean atPeriodEnd) {
        throw notImplemented("cancelSubscription");
    }

    @Override
    public void changePlan(String gatewaySubscriptionId, PlanCode planCode, BillingInterval interval,
                           int extraSeats, boolean prorateImmediately) {
        throw notImplemented("changePlan");
    }

    @Override
    public Optional<GatewaySubscriptionSnapshot> fetchSubscription(String gatewaySubscriptionId) {
        throw notImplemented("fetchSubscription");
    }

    @Override
    public Optional<String> customerPortalUrl(String gatewayCustomerId) {
        throw notImplemented("customerPortalUrl");
    }

    private AppException notImplemented(String operation) {
        log.error("F17: PaddlePaymentGateway.{} — C2 chưa cài (chờ tài khoản Paddle được duyệt). "
                + "Gọi tới đây trên môi trường thật = bật BILLING_MOCK=false quá sớm.", operation);
        return new AppException(ErrorCode.BILLING_GATEWAY_ERROR);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
