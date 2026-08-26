package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.UploadSession;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.review.storage.R2Storage;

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

    /** F1 / edge8: một phiên quá hạn — dọn trọn vẹn hoặc không dọn gì. */
    @Transactional
    public void expireOne(UploadSession session) {
        // Huỷ multipart trước: đây là phần tốn tiền nếu bỏ quên. Dữ liệu sai trạng thái chỉ khó chịu,
        // multipart treo trên R2 thì mỗi tháng gửi hoá đơn.
        r2Storage.abortMultipartUpload(session.getR2Key(), session.getR2UploadId());
        uploadSessionRepository.markAborted(session.getId(), LocalDateTime.now(clock));
        versionRepository.casFailed(session.getVersionId(), "Phiên upload hết hạn trước khi hoàn tất");
        AUDIT_LOG.info("event=REVIEW_UPLOAD_EXPIRED uploadSessionId={} versionId={}",
                session.getId(), session.getVersionId());
    }

    /** F2 / edge7: một version kẹt ở UPLOADED. */
    @Transactional
    public void failStuckUploaded(String versionId, String workspaceId) {
        versionRepository.casFailed(versionId, "Upload không hoàn tất được, vui lòng thử lại");
        AUDIT_LOG.info("event=REVIEW_VERSION_STUCK_UPLOADED versionId={} workspaceId={}", versionId, workspaceId);
    }
}
