package xyz.hustlytasker.review.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.event.ReviewVersionReadyEvent;
import xyz.hustlytasker.review.service.TaskSyncService;

/**
 * RV Giai đoạn B ({@code RV-1}) — nửa "Task" của note READY trong state diagram F16 và bốn cạnh vào A2 của
 * state diagram F07: {@code revokeClientExposureOnNewVersion} → {@code syncTaskFromReviewEvent} → báo manager.
 *
 * <p>Tách khỏi {@link ReviewPipelineListener} vì khác chủ: listener kia là của F06 (pipeline media), còn
 * đây là cánh cửa ghi {@code review → task} duy nhất ({@link TaskSyncService}).
 *
 * <p>Chạy lại được: cả ba bước đều idempotent theo trạng thái (link đã thu hồi thì {@code clientReview}
 * đã null; task đã ở A2 thì cú lật là no-op), và thông báo manager chỉ bắn khi một trong hai bước ĐẦU thật
 * sự đổi dữ liệu — nên chạy lần hai không báo lần hai.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewTaskSyncListener {

    private final TaskSyncService taskSyncService;

    @ApplicationModuleListener
    public void onVersionReady(ReviewVersionReadyEvent event) {
        log.debug("RV-B: xử lý ReviewVersionReadyEvent versionId={} assetId={}", event.versionId(), event.assetId());
        taskSyncService.syncTaskOnVersionReady(
                event.workspaceId(), event.assetId(), event.versionId(), event.uploaderId());
    }
}
