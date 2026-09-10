package xyz.hustlytasker.billing.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.billing.gateway.PaymentGateway;
import xyz.hustlytasker.billing.gateway.WebhookSignatureVerifier;
import xyz.hustlytasker.billing.service.BillingWebhookService;

import java.util.Map;

/**
 * F17 C1 — webhook cổng thanh toán. Path nằm dưới {@code /api/v1/webhooks/**}, đã public + bỏ CSRF ở
 * {@code SecurityConfig} từ F06 E1 (cả HAI chỗ — publicPaths và csrf.ignoringRequestMatchers; thiếu vế CSRF thì
 * cổng ăn 403 rỗng). Cùng path khi mock: {@code FakePaymentGateway} xác minh bằng secret cố định, test POST
 * thẳng vào đây.
 *
 * <p>Đăng ký endpoint ở dashboard Paddle: {@code {APP_BASE_URL}/api/v1/webhooks/paddle} — Caddy phải forward
 * đúng path (Giai đoạn H, cùng loại việc với G4 của Mux).
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@Tag(name = "Billing Webhook", description = "F17 C1: nhận sự kiện thuê bao từ Paddle (hoặc adapter giả)")
public class BillingWebhookController {

    public static final String WEBHOOK_PATH = "/api/v1/webhooks/paddle";

    private final PaymentGateway gateway;
    private final BillingWebhookService webhookService;

    @PostMapping(WEBHOOK_PATH)
    @Operation(summary = "F17 C1: webhook Paddle. Xác minh Paddle-Signature (HMAC-SHA256 kèm ts, lệch quá cửa sổ ⇒ 401), "
            + "ghi sổ WebhookEvent (trùng id ⇒ ack, không xử lý lại), trả 200 ngay; xử lý thật chạy async.")
    public ResponseEntity<Map<String, Object>> receive(
            // required = false cùng lý do MuxWebhookController: endpoint công khai, POST rỗng phải rơi vào 401
            // như mọi chữ ký hỏng, không phải 500 kèm stack trace.
            @RequestBody(required = false) String rawBody,
            @RequestHeader(value = WebhookSignatureVerifier.HEADER, required = false) String signature
    ) {
        if (!gateway.isWebhookSignatureValid(rawBody, signature)) {
            log.warn("F17: từ chối webhook {} vì chữ ký không hợp lệ hoặc quá hạn", gateway.providerName());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("ok", false, "reason", "invalid_signature"));
        }
        boolean isNew = webhookService.recordWebhook(rawBody);
        return ResponseEntity.ok(Map.of("ok", true, "processed", isNew));
    }
}
