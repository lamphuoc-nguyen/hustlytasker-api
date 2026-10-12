package xyz.hustlytasker.review.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.event.ReviewVersionReadyEvent;
import xyz.hustlytasker.review.service.TaskSyncService;

/**
 * RV Giai đoạn B ({@code RV-1}) / status automation v2 §9.1 — nửa "Task" của note READY: V7 (thu hồi link khách,
 * luôn bật) → bảng C1 (V1, E1, E1b) hoặc T3 → báo manager.
 *
 * <p>Tách khỏi {@link ReviewPipelineListener} vì khác chủ: listener kia là của F06 (pipeline media), còn
 * đây là cánh cửa ghi {@code review → task} duy nhất ({@link TaskSyncService}).
 *
 * <p>Chạy lại được (R8, AC2): các cú lật idempotent theo trạng thái, dòng "bỏ qua" khử trùng theo khoá sự kiện, và một
 * READY đã lật task rồi thì lần sau không làm gì — nên chạy lần hai không đổi gì, không báo lần hai.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewTaskSyncListener {

    private final TaskSyncService taskSyncService;

    @ApplicationModuleListener
    public void onVersionReady(ReviewVersionReadyEvent event) {
        log.debug("RV-B: xử lý ReviewVersionReadyEvent versionId={} assetId={}", event.versionId(), event.assetId());
        taskSyncService.syncTaskOnVersionReady(event.workspaceId(), event.assetId(), event.versionId(),
                event.uploaderId(), event.newCut(), event.linksRevokedOrZero());
    }
}
