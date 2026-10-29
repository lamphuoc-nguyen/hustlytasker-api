package xyz.hustlytasker.billing.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.event.BillingWebhookReceivedEvent;
import xyz.hustlytasker.billing.service.BillingWebhookService;

/**
 * Khuôn {@code ReviewPipelineListener.onMuxWebhook}: {@code @ApplicationModuleListener} = async + transactional +
 * event publication registry (V6), nên một lượt xử lý hỏng để lại bản ghi chưa hoàn tất và {@code BillingJanitor}
 * phát lại — không cần retry framework (F16 D8/D12).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BillingWebhookListener {

    private final BillingWebhookService webhookService;

    @ApplicationModuleListener
    public void onWebhook(BillingWebhookReceivedEvent event) {
        log.debug("F17: xử lý BillingWebhookReceivedEvent {}", event.webhookEventId());
        try {
            webhookService.applyWebhook(event.webhookEventId());
        } catch (ConcurrencyFailureException e) {
            // N72 (B5): từ B2 webhook + request người dùng khoá dòng thuê bao nên va chạm gần như không còn; cái sót lại (vd
            // cron không khoá ghi cùng lúc) là chuyện bình thường của khoá lạc quan, không phải sự cố — WARN kèm eventId,
            // dòng sổ ở lại processedAt = NULL và sweep (a) phát lại sau vài phút. applyWebhook chạy transaction riêng
            // (REQUIRES_NEW) nên nuốt ở đây không làm hỏng transaction của listener.
            log.warn("F17: webhook {} va chạm ghi đồng thời ({}) — để sweep phát lại", event.webhookEventId(),
                    e.getClass().getSimpleName());
        }
    }
}
