package xyz.hustlytasker.billing.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
        webhookService.applyWebhook(event.webhookEventId());
    }
}
