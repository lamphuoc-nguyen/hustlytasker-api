package xyz.hustlytasker.billing.gateway;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.billing.config.BillingProperties;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-09-11 — ghim công tắc {@code app.billing.fake-webhooks-enabled}. Secret của {@link FakePaymentGateway} là hằng
 * số công khai trong repo, nên ở prod (công tắc = {@code false}) một chữ ký ĐÚNG với secret đó chính là thứ phải bị
 * từ chối: đó là đường "tự ký sự kiện đã thanh toán" nếu prod lỡ chạy {@code BILLING_MOCK=true}.
 */
class FakePaymentGatewayTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-11T08:00:00Z"), ZoneOffset.UTC);
    private static final String BODY = "{\"event_id\":\"evt_1\",\"event_type\":\"transaction.completed\"}";

    private static FakePaymentGateway gateway(boolean webhooksEnabled) {
        BillingProperties properties = new BillingProperties();
        properties.setFakeWebhooksEnabled(webhooksEnabled);
        return new FakePaymentGateway(properties, JsonMapper.builder().build(), CLOCK);
    }

    @Test
    void webhooksStayOnByDefaultSoTheSuiteKeepsExercisingTheRealSignatureCheck() {
        assertTrue(new BillingProperties().isFakeWebhooksEnabled());
        FakePaymentGateway gateway = gateway(true);
        assertTrue(gateway.isWebhookSignatureValid(BODY, gateway.sign(BODY)));
    }

    @Test
    void prodSwitchRejectsEvenACorrectSignatureForgedWithThePublicConstant() {
        String forged = new WebhookSignatureVerifier(FakePaymentGateway.WEBHOOK_SECRET, 300, CLOCK)
                .sign(BODY, CLOCK.instant().getEpochSecond());

        assertTrue(gateway(true).isWebhookSignatureValid(BODY, forged), "tiền đề: chữ ký giả mạo phải hợp lệ về mặt HMAC");
        assertFalse(gateway(false).isWebhookSignatureValid(BODY, forged));
    }
}
