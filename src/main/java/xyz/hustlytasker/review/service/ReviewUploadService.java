package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.CompleteUploadRequest;
import xyz.hustlytasker.review.dto.request.InitiateUploadRequest;
import xyz.hustlytasker.review.dto.response.InitiateUploadResponse;
import xyz.hustlytasker.review.dto.response.TaskReviewAssetResponse;
import xyz.hustlytasker.review.dto.response.UploadStatusResponse;

/**
 * 4 thao tác của phía client trong luồng upload (Giai đoạn C và D của checklist F06).
 *
 * <p>Cần nhớ khi đọc: giữa {@code initiate} và {@code complete}, server KHÔNG làm gì cả — trình duyệt
 * đang PUT thẳng từng part lên R2 bằng presigned URL. Đó là lý do state {@code UPLOADING} có thể kéo
 * dài hàng chục phút và là lý do tồn tại của janitor.
 */
public interface ReviewUploadService {

    /**
     * C1/C2 (sequence #5-13).
     *
     * @param taskHandoff true ⇒ đường C2: thêm guard "chỉ người được giao task mới được nộp" (#10)
     * @param idempotencyKey giá trị header {@code Idempotency-Key}; gửi lại cùng key ⇒ KÝ LẠI url cho
     *                       phiên cũ, không tạo phiên mới (#16)
     */
    InitiateUploadResponse initiateUpload(String userId,
                                          InitiateUploadRequest request,
                                          String idempotencyKey,
                                          boolean taskHandoff);

    /** D1 (sequence #18-30) — chỗ có CAS claim và transition hồi phục edge2. */
    UploadStatusResponse completeUpload(String userId, String uploadSessionId, CompleteUploadRequest request);

    /** D2 (loop #4): user bấm huỷ. Huỷ multipart trên R2 và đánh version FAILED. */
    UploadStatusResponse abortUpload(String userId, String uploadSessionId);

    /** D3 (sequence #31-32): client poll mỗi 3s, tối đa 1h. */
    UploadStatusResponse getUploadStatus(String userId, String uploadSessionId);

    /**
     * Asset đang được xem xét của một task (nếu có) — xem javadoc {@link TaskReviewAssetResponse}
     * cho lý do endpoint này tồn tại. {@code null} = task chưa có video nào được nộp.
     */
    TaskReviewAssetResponse getReviewAssetForTask(String userId, String taskId, String assetId);
}
