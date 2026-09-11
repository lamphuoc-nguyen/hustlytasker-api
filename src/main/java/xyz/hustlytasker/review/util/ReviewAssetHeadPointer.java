package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Objects;
import java.util.Set;

/**
 * RV Giai đoạn H, quy ước 2 — MỘT luật head cho mọi đường ghi đổi chồng version (xoá / khôi phục version H4, tách / gộp H5):
 * head = version SỐNG, {@code READY}, {@code versionNumber} lớn nhất; không có ⇒ {@code null}.
 *
 * <p>Upload (F06) và webhook Mux vẫn trỏ head theo luồng riêng của chúng lúc READY — không đi qua đây.
 *
 * <p>Caller cầm khoá hàng asset hoặc khoá cây. Đọc {@code currentVersionId} bằng câu scalar, không qua entity: caller thường
 * vừa chạy {@code @Modifying} và entity trong tay nó có thể là bản cũ.
 */
@Component
@RequiredArgsConstructor
public class ReviewAssetHeadPointer {

    /** Quy ước 3 của H: version đang chạy không được xoá / tách / gộp ⇒ {@code 1330}. */
    public static final Set<ReviewPipelineStatus> IN_FLIGHT =
            Set.of(ReviewPipelineStatus.UPLOADING, ReviewPipelineStatus.UPLOADED, ReviewPipelineStatus.PROCESSING);

    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;

    /**
     * Đặt lại head theo luật. Head đổi ⇒ {@code setCurrentVersion} (bump {@code rowVersion}) + {@code clearApprovedStatus}
     * (A6/FR-A04 của F06: phê duyệt gắn với bản cũ).
     *
     * <p>KHÔNG phát sự kiện — caller quyết theo {@code Q-RV-20}: {@link HeadChange#forward()} (head sang bản số lớn hơn, nội
     * dung khách chưa thấy qua link đang cầm) ⇒ bridge như video; head lùi về bản cũ hơn ⇒ không.
     */
    public HeadChange repoint(String workspaceId, String assetId) {
        String current = assetRepository.findCurrentVersionId(assetId);
        ReviewVersion next = versionRepository
                .findFirstByWorkspaceIdAndAssetIdAndPipelineStatusAndDeletedAtIsNullOrderByVersionNumberDesc(
                        workspaceId, assetId, ReviewPipelineStatus.READY)
                .orElse(null);
        String nextId = next == null ? null : next.getId();
        if (Objects.equals(current, nextId)) {
            return new HeadChange(current, nextId, false, false, null);
        }
        Integer currentNumber = current == null ? null : versionRepository.findVersionNumber(current);
        assetRepository.setCurrentVersion(assetId, nextId);
        assetRepository.clearApprovedStatus(assetId, TaskStatusCatalog.COMPLETED);
        boolean forward = next != null && (currentNumber == null || next.getVersionNumber() > currentNumber);
        return new HeadChange(current, nextId, true, forward, next == null ? null : next.getUploaderId());
    }

    /**
     * @param toUploaderId người up bản head mới — actor của thông báo manager nếu caller bridge
     */
    public record HeadChange(String fromVersionId, String toVersionId, boolean changed, boolean forward, String toUploaderId) {
    }
}
