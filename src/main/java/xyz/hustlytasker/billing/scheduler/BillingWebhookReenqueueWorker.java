package xyz.hustlytasker.billing.scheduler;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.event.BillingWebhookReceivedEvent;

/**
 * Khuôn {@code ReviewWebhookReenqueueWorker} (F16 D8): {@code @Transactional} là BẮT BUỘC — event publication
 * registry (V6) chỉ ghi bản ghi khi publish xảy ra trong một transaction; publish ngoài transaction thì listener
 * async chạy "mồ côi", hỏng là mất, và sweep không còn gì để phát lại. Tách thành bean riêng vì self-invocation
 * trong {@code BillingJanitor} không đi qua proxy.
 */
@Component
@RequiredArgsConstructor
public class BillingWebhookReenqueueWorker {

    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public void republish(String webhookEventId) {
        eventPublisher.publishEvent(new BillingWebhookReceivedEvent(webhookEventId));
    }
}
