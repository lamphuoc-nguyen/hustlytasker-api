package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.event.MuxWebhookReceivedEvent;

/**
 * F16 D8 — phát lại <b>một</b> {@link MuxWebhookReceivedEvent}, trong transaction của riêng nó.
 *
 * <h2>⚠️ {@code @Transactional} ở đây là BẮT BUỘC, không phải trang trí</h2>
 * Bản đầu của sweep (d) gọi {@code eventPublisher.publishEvent(...)} thẳng từ vòng lặp của
 * {@link ReviewUploadJanitor}, tức <b>ngoài mọi transaction</b>. Điều đó KHÔNG chạy, và nó không chạy
 * một cách <b>im lặng</b>: {@code ReviewPipelineListener.onMuxWebhook} mang
 * {@code @ApplicationModuleListener}, thứ mở ra thành {@code @TransactionalEventListener(AFTER_COMMIT)},
 * và một {@code @TransactionalEventListener} có {@code fallbackExecution = false} (mặc định) sẽ
 * <b>bỏ qua sự kiện</b> khi không có transaction nào đang chạy — chỉ để lại một dòng log mức DEBUG.
 *
 * <p>Hậu quả nếu để nguyên: cron chạy "xanh", log in ra "đã phát lại N webhook", và <b>không webhook
 * nào được xử lý</b>. Đúng hình dạng của F04-1 (cron chạy xanh mà không dọn được dòng nào), lần này ở
 * tầng sự kiện thay vì tầng transaction — và cũng là lý do mọi test của sweep này phải đi qua
 * scheduler thật với Postgres thật, chứ Mockito không bao giờ thấy được.
 *
 * <p>Có transaction thì hai thứ đúng trở lại cùng lúc: listener AFTER_COMMIT được kích hoạt, và
 * Spring Modulith ghi được dòng {@code event_publication} (migration V6) — tức sự kiện phát lại cũng
 * <b>bền</b> y như sự kiện gốc do {@code recordWebhook} phát ra. Một sweep phục hồi mà bản thân nó
 * mất sự kiện khi app chết giữa chừng thì không phục hồi được gì.
 *
 * <h2>Vì sao MỘT transaction cho MỘT sự kiện</h2>
 * Cùng lý lẽ per-item của {@code ReviewUploadJanitorWorker} và {@code ReviewTrashPurgeWorker}: gộp cả
 * lô vào một transaction thì một sự kiện hỏng kéo theo mọi sự kiện đã phát trong lô đó, và không cái
 * nào tới được listener.
 *
 * <p>Bean riêng vì {@code @Transactional} chỉ có hiệu lực qua proxy Spring — để method này nằm cùng
 * class với vòng lặp gọi nó là self-invocation, proxy bị bỏ qua, và ta quay lại đúng chỗ cũ.
 */
@Component
@RequiredArgsConstructor
public class ReviewWebhookReenqueueWorker {

    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public void republish(String webhookEventId) {
        eventPublisher.publishEvent(new MuxWebhookReceivedEvent(webhookEventId));
    }
}
