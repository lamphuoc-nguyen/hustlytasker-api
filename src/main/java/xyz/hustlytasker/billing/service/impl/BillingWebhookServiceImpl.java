package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.event.BillingWebhookReceivedEvent;
import xyz.hustlytasker.billing.gateway.GatewayEvent;
import xyz.hustlytasker.billing.gateway.PaymentGateway;
import xyz.hustlytasker.billing.service.BillingWebhookService;
import xyz.hustlytasker.billing.service.SubscriptionLifecycleService;
import xyz.hustlytasker.webhook.entity.WebhookEvent;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Khuôn {@code ReviewPipelineServiceImpl.recordWebhook}/{@code applyWebhook} của F06, đổi provider. Cột
 * {@code provider} ghi {@code gateway.providerName()} ({@code paddle} thật, {@code fake} khi mock) — sweep của
 * {@code BillingJanitor} lọc đúng provider đó, nên sự kiện Mux và sự kiện thanh toán không bao giờ chạm nhau
 * dù chung bảng (F16 D8 đã trả trước vị ngữ này).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillingWebhookServiceImpl implements BillingWebhookService {

    private final PaymentGateway gateway;
    private final WebhookEventRepository webhookEventRepository;
    private final SubscriptionLifecycleService lifecycle;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    @Override
    @Transactional
    public boolean recordWebhook(String rawBody) {
        GatewayEvent event = gateway.parseEvent(rawBody);
        // id do CỔNG cấp là khoá chính: retry thứ hai của cùng sự kiện va PRIMARY KEY, ON CONFLICT DO NOTHING
        // nuốt nó — 0 dòng = đã thấy rồi, chỉ ack.
        int inserted = webhookEventRepository.insertIfAbsent(
                event.id(), gateway.providerName(), event.type(), rawBody, LocalDateTime.now(clock));
        if (inserted == 0) {
            log.debug("F17: webhook {} {} đã có trong sổ, ack và bỏ qua", gateway.providerName(), event.id());
            return false;
        }
        // Publish TRONG transaction: event publication (V6) ghi cùng commit với dòng sổ — mất một trong hai là
        // không thể (khuôn ReviewWebhookReenqueueWorker giải thích vì sao @Transactional ở đây là bắt buộc).
        eventPublisher.publishEvent(new BillingWebhookReceivedEvent(event.id()));
        return true;
    }

    @Override
    @Transactional
    public void applyWebhook(String webhookEventId) {
        WebhookEvent row = webhookEventRepository.findById(webhookEventId).orElse(null);
        if (row == null) {
            log.warn("F17: webhook {} không có trong sổ — bỏ qua", webhookEventId);
            return;
        }
        if (row.getProcessedAt() != null) {
            return; // phát lại trùng (sweep) — no-op theo cấu tạo.
        }
        if (!gateway.providerName().equals(row.getProvider())) {
            log.error("F17: webhook {} có provider '{}' nhưng gateway đang chạy là '{}' — không áp dụng",
                    webhookEventId, row.getProvider(), gateway.providerName());
            return;
        }
        GatewayEvent event = gateway.parseEvent(row.getPayload());
        boolean handled = lifecycle.applyGatewayEvent(event, row);
        if (!handled) {
            log.info("F17: webhook {} ({}) chưa xử lý được — để lại cho sweep phát lại", event.id(), event.type());
            return;
        }
        int marked = webhookEventRepository.markProcessed(webhookEventId, LocalDateTime.now(clock));
        if (marked == 0) {
            log.debug("F17: webhook {} đã được đánh processed bởi một lượt khác", webhookEventId);
        }
    }
}
