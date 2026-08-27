package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.GuestDecision;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.event.GuestDecisionRecordedEvent;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.GuestDecisionBackupService;
import xyz.hustlytasker.review.service.TaskSyncService;

import java.util.Objects;

/**
 * F08 C10 / A14 — xem javadoc {@link GuestDecisionBackupService} cho vai trò của class này.
 *
 * <p><b>Bốn step của cụm 4, ánh xạ 1-1:</b>
 * <ol>
 *   <li>msg#61 {@code load-state} — đọc LẠI {@code reviewState} và {@code isHead} từ DB.</li>
 *   <li>msg#62 {@code superseded} — nếu khác ảnh chụp trong sự kiện thì bỏ hẳn, ghi log.</li>
 *   <li>msg#63 {@code sync-task-revision} — chỉ nhánh {@code request_changes}.</li>
 *   <li>msg#64 {@code settle-client-review} — chỉ nhánh {@code approve}.</li>
 * </ol>
 *
 * <p><b>Nhánh {@code request_changes} vs {@code approve} ở step 3/4 là phát hiện của A0</b>
 * (§5.6(2)): bản tóm tắt đầu tiên của checklist bỏ sót hẳn khối {@code alt [request_changes]} nằm
 * BÊN TRONG nhánh {@code valid} của cụm 4 (y=4430), khiến cụm này đọc như "luôn chạy cả hai bước".
 * Chạy cả hai là sai: một quyết định approve sẽ vừa đóng dấu {@code clientReview=APPROVED} vừa kéo
 * Task sang A6 như thể khách vừa đòi sửa.
 *
 * <p><b>Bước 5 của diagram ({@code task-feed-audit}, msg#65) KHÔNG được dựng lại ở đây — cố ý.</b>
 * Nó ghi vào feed của Task với hai chuỗi {@code task.client_approved}/{@code task.client_changes_requested};
 * bảng đứng sau feed đó là {@code TaskComment} ({@code authorType}/{@code viaShareLinkId}, V1:1566),
 * và bảng đó CHƯA có entity Java nào trong dự án — nó thuộc một feature khác chưa được port. Dựng
 * một entity mới cho module {@code task} từ trong F08 là mở đúng loại cửa mà checklist §5 nói F08
 * không được mở. Dấu vết của quyết định khách vẫn được ghi đủ ở hai nơi có thật: một dòng
 * {@code ReviewActivity} (đường đồng bộ, §4 luật 4) và một dòng {@code TaskStatusHistory} nguồn
 * {@code GUEST} (A10). Đây là một khoảng LỆCH có ý thức so với diagram, không phải một bước bị quên.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GuestDecisionBackupServiceImpl implements GuestDecisionBackupService {

    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;
    private final TaskSyncService taskSyncService;

    @Override
    @Transactional
    public boolean replay(GuestDecisionRecordedEvent event) {
        // Step 1 (msg#61): load-state. Đọc lại từ DB, KHÔNG tin ảnh chụp trong sự kiện — cả điểm
        // của bước này là phát hiện thế giới đã đổi kể từ lúc sự kiện được phát.
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(event.versionId()).orElse(null);
        if (version == null) {
            log.info("F08 C10: bỏ qua — versionId={} không còn tồn tại", event.versionId());
            return false;
        }
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(version.getAssetId()).orElse(null);
        if (asset == null) {
            log.info("F08 C10: bỏ qua — assetId={} không còn tồn tại", version.getAssetId());
            return false;
        }
        boolean isHeadNow = Objects.equals(asset.getCurrentVersionId(), version.getId());

        // Step 2 (msg#62): superseded. HAI điều kiện, và cả hai đều cần thiết:
        //  - reviewState hiện tại khác quyết định của sự kiện ⇒ khách đã đổi ý sau đó (hoặc một sự
        //    kiện khác đã xử lý xong). Đồng bộ lúc này chính là ÂM THẦM LÙI trạng thái mới về cũ.
        //  - bản này không còn là HEAD ⇒ editor đã up bản mới; quyết định trên bản cũ không được
        //    phép còn tác động tới Task nữa (§4 luật 2).
        // Sự kiện được phát khi bản đó ĐANG là head (event.head()) mà giờ không còn, cũng rơi vào
        // đây. Trường hợp sự kiện vốn đã không phải head thì đường đồng bộ đã không đụng Task, và
        // backup cũng không được đụng — cùng một câu điều kiện lo cả hai.
        if (version.getReviewState() != event.decidedState() || !isHeadNow || !event.head()) {
            log.info("event=share_decision.superseded versionId={} decided={} now={} headThen={} headNow={}",
                    event.versionId(), event.decidedState(), version.getReviewState(), event.head(), isHeadNow);
            return false;
        }

        String taskId = asset.getTaskId();
        if (taskId == null) {
            return false;
        }

        // Step 3/4 (msg#63-64): nhánh theo loại quyết định — xem javadoc class. Cả hai method dưới
        // đây đã idempotent sẵn ở tầng SQL (`IS DISTINCT FROM` trong WHERE, và luật status hẹp của
        // guestChangesTargetStatus): chạy lần thứ hai sau đường đồng bộ ⇒ 0 dòng, không bơm thêm một
        // nhịp `version` nào của Task và không đá vào CAS của ai. Đó là điều kiện để listener này
        // được phép retry — không phải một cái cờ "đã chạy chưa" nào cả.
        boolean changed = event.decision() == GuestDecision.REQUEST_CHANGES
                ? taskSyncService.syncTaskOnGuestChangesRequested(taskId, event.guestSessionId())
                : taskSyncService.settleTaskOnGuestApproved(taskId, event.guestSessionId());

        if (changed) {
            // Đường bình thường KHÔNG đi qua đây (xem javadoc interface): tới được đây nghĩa là
            // đường đồng bộ đã thất bại một phần và backup vừa vá lại. Log ở mức WARN để nó nổi lên
            // trong log thật, chứ không lẫn vào hàng nghìn dòng no-op.
            log.warn("F08 C10: backup đã vá một đồng bộ Task còn thiếu — taskId={} versionId={} decision={}",
                    taskId, event.versionId(), event.decision());
        }
        return changed;
    }
}
