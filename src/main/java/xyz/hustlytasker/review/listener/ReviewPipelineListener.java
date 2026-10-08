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
 *
 * <h2>⚠️ KHÔNG CÓ RETRY BUDGET NÀO Ở ĐÂY — đừng đọc diagram rồi cho là có (F16 D12)</h2>
 * Class diagram của F16 gắn cho mỗi Inngest function một số lần thử lại (<b>4/4/2/4</b>), và msg#56 vẽ
 * hẳn một {@code throw để Inngest retry (tối đa 4)}. <b>Những con số đó là cấu hình của Inngest và không
 * port sang đây.</b> {@code spring-retry} không có trên classpath (đã kiểm {@code pom.xml}), nên thêm nó là
 * một quyết định dependency chứ không phải một dòng cấu hình — và D12 đã từ chối nó vì sẽ nhân đôi một
 * lưới đỡ đã có.
 *
 * <p><b>Đường phục hồi thật sự là hai janitor sweep, không phải một framework:</b>
 * <ul>
 *   <li>{@code ReviewUploadJanitor.reconcileStuckProcessingVersions()} (sweep <b>c</b>, 10 phút/lần) —
 *       version kẹt ở {@code PROCESSING} vì webhook lạc mất: tự đi hỏi Mux.</li>
 *   <li>{@code ReviewUploadJanitor.reenqueueUnprocessedWebhooks()} (sweep <b>d</b>, mỗi giờ, F16 D8) —
 *       webhook đã ghi sổ nhưng {@link #onMuxWebhook} hỏng: phát lại sự kiện. Sau 7 ngày không phải im
 *       lặng bỏ cuộc mà log {@code WARN} kèm id — xem {@code OPEN_ITEMS.md} <b>H19</b>, đó chính là cơ
 *       chế sinh bằng chứng cho câu hỏi "có cần retry thật không".</li>
 * </ul>
 * Chên lệch quan trọng giữa hai mô hình: Inngest thử lại trong vài giây-phút, hai sweep này thử lại sau
 * 10 phút / 1 giờ. Độ trễ khác, nhưng không có sự kiện nào rơi mất — và đó là đánh đổi D12 chọn.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewPipelineListener {

    private final ReviewPipelineService pipelineService;

    /** #33-38: version VIDEO vừa nằm yên trên R2 ⇒ sniff nội dung rồi giao cho Mux. */
    @ApplicationModuleListener
    public void onUploadCompleted(ReviewUploadCompletedEvent event) {
        // OC C6 (N39(5)): INFO — ở DEBUG thì log prod không có dòng nào giữa complete và READY.
        log.info("F06: xử lý ReviewUploadCompletedEvent versionId={}", event.versionId());
        pipelineService.dispatchToMux(event.versionId());
    }

    /** #45-49: áp dụng một webhook đã ghi sổ. */
    @ApplicationModuleListener
    public void onMuxWebhook(MuxWebhookReceivedEvent event) {
        log.info("F06: xử lý MuxWebhookReceivedEvent webhookEventId={}", event.webhookEventId());
        pipelineService.applyWebhook(event.webhookEventId());
    }
}
