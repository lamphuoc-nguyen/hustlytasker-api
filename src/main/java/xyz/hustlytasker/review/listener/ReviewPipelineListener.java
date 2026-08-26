package xyz.hustlytasker.review.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.event.MuxWebhookReceivedEvent;
import xyz.hustlytasker.review.event.ReviewUploadCompletedEvent;
import xyz.hustlytasker.review.service.ReviewPipelineService;

/**
 * Nơi Inngest của bản Next.js cũ được thay bằng Spring Modulith durable events (quyết định A1).
 *
 * <p>{@code @ApplicationModuleListener} = {@code @TransactionalEventListener(AFTER_COMMIT)} +
 * {@code @Async} + {@code @Transactional(REQUIRES_NEW)}, cộng thêm phần quan trọng nhất: sự kiện được
 * GHI XUỐNG BẢNG {@code event_publication} trong cùng transaction đã phát ra nó. Hệ quả:
 * <ul>
 *   <li>App chết giữa lúc Mux đang xử lý ⇒ khởi động lại vẫn còn việc để làm.</li>
 *   <li>Listener ném lỗi ⇒ sự kiện KHÔNG được đánh dấu hoàn tất và sẽ được thử lại.</li>
 *   <li>Transaction phát sự kiện rollback ⇒ sự kiện biến mất cùng nó, không có "đã gửi đi rồi".</li>
 * </ul>
 * Đó là ba tính chất mà một {@code @Async} thường KHÔNG có, và là lý do bảng {@code event_publication}
 * (migration V6) tồn tại.
 *
 * <p>Vì sự kiện có thể chạy lại, mọi thao tác trong {@link ReviewPipelineService} phải chịu được việc
 * bị gọi hai lần — đó là lý do các guard {@code PROCESSING + null} và {@code processedAt} tồn tại.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewPipelineListener {

    private final ReviewPipelineService pipelineService;

    /** #33-38: version VIDEO vừa nằm yên trên R2 ⇒ sniff nội dung rồi giao cho Mux. */
    @ApplicationModuleListener
    public void onUploadCompleted(ReviewUploadCompletedEvent event) {
        log.debug("F06: xử lý ReviewUploadCompletedEvent versionId={}", event.versionId());
        pipelineService.dispatchToMux(event.versionId());
    }

    /** #45-49: áp dụng một webhook đã ghi sổ. */
    @ApplicationModuleListener
    public void onMuxWebhook(MuxWebhookReceivedEvent event) {
        log.debug("F06: xử lý MuxWebhookReceivedEvent webhookEventId={}", event.webhookEventId());
        pipelineService.applyWebhook(event.webhookEventId());
    }
}
