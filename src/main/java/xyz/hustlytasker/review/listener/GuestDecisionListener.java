package xyz.hustlytasker.review.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.event.GuestDecisionRecordedEvent;
import xyz.hustlytasker.review.service.GuestDecisionBackupService;

/**
 * F08 C10 — chỗ {@code ReviewShareDecisionFn} của Inngest ("retries 4, idempotent") được thay bằng
 * sự kiện bền của Modulith, đúng khuôn {@link ReviewPipelineListener} đã dựng cho F06.
 *
 * <p>Class này cố ý mỏng: mọi luật nằm ở {@link GuestDecisionBackupService}, để chúng có thể được
 * test bằng lời gọi thẳng mà không phải dựng cả cơ chế sự kiện. Cùng lựa chọn với
 * {@code ReviewPipelineListener} → {@code ReviewPipelineService}.
 *
 * <p><b>KHÔNG try/catch ở đây.</b> Ném ra ngoài mới là hành vi đúng với một sự kiện bền: lỗi ⇒ dòng
 * trong {@code event_publication} không được đánh dấu hoàn tất ⇒ thử lại. Nuốt exception là biến
 * bản sao lưu thành một thứ chạy đúng một lần rồi im lặng bỏ cuộc — tức mất chính tính chất khiến
 * nó tồn tại.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GuestDecisionListener {

    private final GuestDecisionBackupService backupService;

    @ApplicationModuleListener
    public void onGuestDecisionRecorded(GuestDecisionRecordedEvent event) {
        log.debug("F08 C10: xử lý GuestDecisionRecordedEvent versionId={} decision={}",
                event.versionId(), event.decision());
        backupService.replay(event);
    }
}
