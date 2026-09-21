package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.UploadSession;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.review.storage.R2Storage;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * OC C1 + C3 — MỘT đường bỏ một version không bao giờ thành nội dung dùng được: huỷ upload, phiên hết hạn, FAILED quá hạn giữ.
 *
 * <p>Trước C3 ba đường đó mỗi đường làm một nửa: abort/expire chỉ đánh FAILED, không trả counter thư mục mà F06 đã cộng lúc
 * initiate và để lại asset rỗng (N34(1), N40(7/7b)). Gom về đây vì counter chỉ được trừ <b>đúng một lần</b>: version đã bị bỏ
 * thì cũng đã vào thùng rác, và lượt sau (sweep C1, người dùng xoá) thấy {@code deletedAt} ⇒ không trừ nữa.
 *
 * <p>Luật cùng xoá version lẻ của RV H4: bản sống cuối của asset ⇒ asset đi theo ({@code itemCount -1}); còn bản khác ⇒ chỉ
 * version ({@code itemCount} giữ). {@code totalSizeBytes} trừ {@code sizeBytes} — đúng số F06 đã cộng.
 *
 * <p>Caller: trong {@code @Transactional}, đã đánh FAILED (hoặc đã kiểm nó FAILED). Khoá hàng asset lấy ở đây (lấy lại trong
 * cùng transaction là no-op). Chống trừ hai lần bằng số dòng của {@code softDeleteBatch} ({@code deletedAt IS NULL} trong
 * WHERE), không bằng entity trong tay caller — entity đó có thể là bản cũ.
 *
 * <p>{@code deleteObject} SAU các câu ghi: R2 ném ⇒ rollback. Xoá object không tồn tại là no-op trên R2/S3.
 */
@Component
@RequiredArgsConstructor
public class ReviewVersionDiscarder {

    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;
    private final ReviewFolderRepository folderRepository;
    private final UploadSessionRepository uploadSessionRepository;
    private final ReviewAssetHeadPointer headPointer;
    private final R2Storage r2Storage;
    private final Clock clock;

    /**
     * @param actorId người bỏ ({@code null} = hệ thống/janitor) — ghi vào {@code deletedById}
     * @return {@code null} nếu không có gì để làm (asset không còn / version đã ở thùng rác)
     */
    public Discarded discard(ReviewVersion version, String actorId) {
        ReviewAsset asset = assetRepository.findAndLockById(version.getAssetId()).orElse(null);
        if (asset == null) {
            return null;
        }
        String workspaceId = version.getWorkspaceId();
        String folderId = asset.getFolderId();
        List<ReviewVersion> live = versionRepository
                .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(workspaceId, asset.getId());
        boolean lastLive = live.size() == 1 && live.get(0).getId().equals(version.getId());
        LocalDateTime now = LocalDateTime.now(clock);
        String batchId = UUID.randomUUID().toString();

        if (versionRepository.softDeleteBatch(workspaceId, List.of(version.getId()), now, actorId, batchId) == 0) {
            return null;   // đã ở thùng rác ⇒ counter đã được trừ bởi đường đó
        }
        if (lastLive) {
            assetRepository.softDeleteBatch(workspaceId, List.of(asset.getId()), now, actorId, batchId);
        }
        long size = version.getSizeBytes() == null ? 0L : version.getSizeBytes();
        folderRepository.addToCounters(folderId, lastLive ? -1 : 0, -size);
        if (!lastLive && Objects.equals(assetRepository.findCurrentVersionId(asset.getId()), version.getId())) {
            // Head chỉ trỏ READY nên bản bị bỏ không lẽ là head — phòng dữ liệu cũ; head chỉ lùi ⇒ không bridge.
            headPointer.repoint(workspaceId, asset.getId());
        }

        Set<String> keys = new LinkedHashSet<>();
        if (version.getR2Key() != null) {
            keys.add(version.getR2Key());
        }
        uploadSessionRepository.findByVersionId(version.getId())
                .map(UploadSession::getR2Key)
                .ifPresent(keys::add);
        keys.forEach(r2Storage::deleteObject);
        return new Discarded(batchId, lastLive);
    }

    /** @param assetTrashed bản sống cuối ⇒ asset cũng vào thùng rác cùng {@code batchId} */
    public record Discarded(String batchId, boolean assetTrashed) {
    }
}
