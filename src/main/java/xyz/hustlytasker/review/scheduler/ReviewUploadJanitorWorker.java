package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.UploadSession;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.review.util.ReviewVersionDiscarder;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Đơn vị công việc của {@link ReviewUploadJanitor}, tách ra thành bean riêng vì lý do KỸ THUẬT chứ
 * không phải thẩm mỹ: {@code @Transactional} chỉ có hiệu lực khi lời gọi đi qua proxy Spring. Để
 * method này nằm cùng class với vòng lặp gọi nó thì đó là self-invocation — proxy bị bỏ qua, không có
 * transaction nào cả, và mỗi câu lệnh tự commit riêng.
 *
 * <p>Hậu quả nếu để vậy: dọn được nửa chừng (đã abort multipart, đã đánh dấu session, chưa kịp đánh
 * FAILED cho version) thì version nằm lại {@code UPLOADING} vĩnh viễn — và lần quét sau sẽ KHÔNG thấy
 * nó nữa vì session đã có {@code abortedAt}. Một trạng thái không đường nào chạm tới được, sinh ra
 * bởi đúng một dấu {@code @Transactional} đặt sai chỗ.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewUploadJanitorWorker {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final UploadSessionRepository uploadSessionRepository;
    private final ReviewVersionRepository versionRepository;
    private final R2Storage r2Storage;
    private final Clock clock;
    /** OC C1 — khoá asset trước khi kiểm tư cách ở {@link #trashExpiredFailed}. */
    private final ReviewAssetRepository assetRepository;
    /** OC C1 + C3 — đường bỏ version dùng chung. */
    private final ReviewVersionDiscarder discarder;

    /**
     * F1 / edge8: một phiên quá hạn — dọn trọn vẹn hoặc không dọn gì.
     *
     * <p><b>OC C3 (N34(1) + N40(7b)):</b> sau khi đánh FAILED, version đi thẳng vào thùng rác qua {@link ReviewVersionDiscarder}:
     * trả counter thư mục F06 đã cộng, không để lại asset rỗng, xoá object (single-part có thể đã PUT xong mà không complete).
     * Nếu version đã ở READY (casFailed 0 dòng) thì KHÔNG bỏ — phiên cũ của một bản dùng được không phải rác.
     */
    @Transactional
    public void expireOne(UploadSession session) {
        // Huỷ multipart trước: đây là phần tốn tiền nếu bỏ quên. Dữ liệu sai trạng thái chỉ khó chịu,
        // multipart treo trên R2 thì mỗi tháng gửi hoá đơn.
        r2Storage.abortMultipartUpload(session.getR2Key(), session.getR2UploadId());
        uploadSessionRepository.markAborted(session.getId(), LocalDateTime.now(clock));
        int failed = versionRepository.casFailed(
                session.getVersionId(), "Phiên upload hết hạn trước khi hoàn tất", LocalDateTime.now(clock));
        if (failed == 1) {
            versionRepository.findById(session.getVersionId()).ifPresent(version -> discarder.discard(version, null));
        }
        AUDIT_LOG.info("event=REVIEW_UPLOAD_EXPIRED uploadSessionId={} versionId={}",
                session.getId(), session.getVersionId());
    }

    /** F2 / edge7: một version kẹt ở UPLOADED. */
    @Transactional
    public void failStuckUploaded(String versionId, String workspaceId) {
        versionRepository.casFailed(versionId, "Upload không hoàn tất được, vui lòng thử lại", LocalDateTime.now(clock));
        AUDIT_LOG.info("event=REVIEW_VERSION_STUCK_UPLOADED versionId={} workspaceId={}", versionId, workspaceId);
    }

    /**
     * <b>OC C1 (N51 · Q-OC-9)</b> — một version FAILED đã quá hạn giữ ⇒ thùng rác + counter thư mục + object R2, qua
     * {@link ReviewVersionDiscarder} (cùng đường với abort/expire của C3 — counter chỉ trừ một lần). Mục vào thùng rác với
     * {@code deletedById = null} (hệ thống) nên vẫn khôi phục được như mọi mục khác.
     *
     * <p>Kiểm lại dưới khoá: giữa lúc quét và lúc tới lượt, người dùng có thể đã tự xoá nó hoặc cả asset.
     *
     * @return {@code true} nếu đã dọn
     */
    @Transactional
    public boolean trashExpiredFailed(String versionId, String assetId, LocalDateTime cutoff) {
        ReviewAsset asset = assetRepository.findAndLockById(assetId).orElse(null);
        // Đọc version SAU khoá, lần đầu trong transaction này — không có bản cache cũ nào che mất trạng thái thật.
        ReviewVersion version = versionRepository.findById(versionId).orElse(null);
        if (asset == null || asset.getDeletedAt() != null || version == null || version.getDeletedAt() != null
                || version.getPipelineStatus() != ReviewPipelineStatus.FAILED
                || version.getUpdatedAt() == null || !version.getUpdatedAt().isBefore(cutoff)) {
            return false;
        }
        ReviewVersionDiscarder.Discarded discarded = discarder.discard(version, null);
        if (discarded == null) {
            return false;
        }
        AUDIT_LOG.info("event=REVIEW_VERSION_FAILED_TRASHED versionId={} workspaceId={} assetId={} assetTrashed={} batchId={}",
                versionId, version.getWorkspaceId(), assetId, discarded.assetTrashed(), discarded.batchId());
        return true;
    }
}
