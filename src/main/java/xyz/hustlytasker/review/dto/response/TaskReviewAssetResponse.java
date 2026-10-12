package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * Trả về từ {@code GET /api/v1/tasks/{taskId}/review-asset}.
 *
 * <p>Không endpoint nào khác của F06/F07 cho phép tra ngược "task này đang có asset nào" — assetId/
 * versionId chỉ lộ ra một lần, trong response của initiate/complete. Endpoint này tồn tại để một
 * trang review có thể tự tìm lại video sau khi rời đi và quay lại, thay vì chỉ dùng được trong đúng
 * phiên vừa upload.
 *
 * <p>{@code null} (toàn bộ response, không phải riêng field) nghĩa là task chưa có video nào được nộp —
 * đây là trạng thái bình thường, không phải lỗi.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskReviewAssetResponse {

    private String assetId;
    private String versionId;
    private Integer versionNumber;
    private String fileName;
    private ReviewMediaKind mediaKind;
    private Long sizeBytes;
    private Integer durationMs;
    private ReviewPipelineStatus pipelineStatus;
    private ReviewState reviewState;
    /** Only set when {@code pipelineStatus == FAILED}. */
    private String errorMessage;
    private LocalDateTime createdAt;
    /**
     * RV C3 — status gắn trên asset (chuỗi status Task, null = chưa đặt) và {@code rowVersion} để trang review gửi lại
     * làm {@code expectedRowVersion}. Trước đây không đường đọc nào của trang review trả hai trường này, nên
     * {@code PUT .../status} không có giá trị hiện tại để hiển thị hay để CAS.
     */
    private String statusId;
    private Integer rowVersion;

    /**
     * OC C7 (N34(3) · Q-OC-11 = (a)) — head của CÙNG asset ({@code ReviewAsset.currentVersionId}: bản READY số lớn nhất, bản
     * khách đang thấy). Các trường ở trên vẫn là bản TẠO GẦN NHẤT (có thể UPLOADING/PROCESSING/FAILED) để trang review hiện
     * tiến trình; hai trường này cho phép vẫn phát/comment bản head trong lúc đó. {@code null} = asset chưa có bản READY nào.
     * Bằng {@code versionId} khi bản mới nhất chính là head.
     */
    private String headVersionId;
    private Integer headVersionNumber;

    /** Velox — whether the caller may Approve &amp; send this task's cut to the client (see {@code ReviewSendPolicy}). */
    private boolean callerCanSendToClient;

    /**
     * Spec v2 §7.2 T2 (W7) — when the TASK reopens for changes by itself if the client adds nothing more (an instant, with
     * its zone): the very reading the job fires on and the client's own page shows
     * ({@code ClientFeedbackReopenService#reopensAt}). Null when T2 is not in effect (T2 or C2 off) or nothing is
     * waiting — no qualifying client comment, or the client already decided. Task-level: the same on every output of the
     * task.
     */
    private Instant reopensAt;
}
