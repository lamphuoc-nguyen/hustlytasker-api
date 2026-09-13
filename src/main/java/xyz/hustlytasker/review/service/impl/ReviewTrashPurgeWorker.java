package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;

import java.time.LocalDateTime;

/**
 * F16 D9 — đơn vị công việc của {@link ReviewTrashPurgeServiceImpl}: xoá <b>đúng một</b> version, trong
 * transaction của riêng nó.
 *
 * <p>Tách thành bean riêng vì lý do KỸ THUẬT, y hệt {@code ReviewUploadJanitorWorker} của F06:
 * {@code @Transactional} chỉ có hiệu lực khi lời gọi đi qua proxy Spring, nên để method này nằm cùng
 * class với vòng lặp gọi nó là self-invocation — proxy bị bỏ qua và mỗi câu lệnh tự commit riêng.
 *
 * <p><b>Và ở đây nó còn mang một vai trò thứ hai, quan trọng hơn: nó LÀ cái mốc "sau khi commit".</b>
 * D9.1 yêu cầu mọi lời gọi Mux/R2 nằm ngoài transaction. Khi {@link #deleteOne} trả về, transaction
 * của nó đã commit xong — nên service gọi nó chỉ cần dọn media <i>sau</i> lời gọi này, và thứ tự đó là
 * thứ tự đúng theo nghĩa đen chứ không phải theo quy ước. Đảo lại (xoá media trong transaction) sẽ
 * biến chế độ hỏng từ "media mồ côi, dọn tay được" thành "hàng dữ liệu trỏ tới media đã mất, không
 * dựng lại được".
 *
 * <p>{@link PurgedVersion} tồn tại vì cùng lý do: sau khi hàng đã bị xoá, không còn cách nào đọc lại
 * {@code muxAssetId}/{@code r2Key} của nó. Phải chụp lại TRƯỚC khi xoá, trong cùng transaction — kể cả
 * câu trả lời "object này còn ai dùng chung không" (RV H1).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewTrashPurgeWorker {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;

    /**
     * Xoá cứng một version và trả về những gì cần dọn ở ngoài DB.
     *
     * <p><b>RV H1 ({@code RV-26}) — kiểm lại dưới khoá.</b> Lượt quét chạy NGOÀI transaction này, nên giữa lúc quét và
     * lúc xoá hàng có thể đã được khôi phục (P6 restore) hoặc vừa thành head. {@code SELECT … FOR UPDATE} rồi kiểm lại
     * đúng ba điều kiện của {@code findPurgeCandidates} — còn trong thùng rác, quá {@code cutoff}, không là head; sai
     * một ⇒ trả {@code null}, không xoá. Khoá hàng version chặn cả hai đường đua: restore ghi chính hàng này nên xếp
     * hàng sau ta; lệnh trỏ {@code currentVersionId} tới nó phải kiểm FK (khoá KEY SHARE) nên cũng xếp hàng, và sau
     * khi ta commit thì nó vỡ FK thay vì để {@code ON DELETE SET NULL} âm thầm xoá head.
     *
     * <p><b>RV H1 ({@code RV-10}) — media dùng chung.</b> Từ copy H6, {@code r2Key}/{@code thumbnailKey}/
     * {@code muxPlaybackId} không còn 1-1 với version. Đếm hàng KHÁC (sống hay trong thùng rác, mọi workspace) cùng
     * khoá TRONG transaction này; còn ⇒ đánh dấu dùng chung và service không xoá object đó. Hàng này giữ
     * {@code muxAssetId} mà playback còn hàng khác dùng ⇒ chuyển {@code muxAssetId} cho hàng cũ nhất trong số đó
     * (webhook Mux khớp theo cột này; UNIQUE nên xoá + flush hàng này TRƯỚC khi gán). Hai lượt purge song song trên
     * hai hàng cùng key có thể cùng thấy "còn hàng kia" và cùng giữ object — chiều hỏng là object mồ côi, không phải
     * xoá nhầm; cron chỉ có một thread nên không xảy ra trong thực tế.
     *
     * <p><b>Cascade đi kèm, đã biết và đã chấp nhận (D9.2):</b> {@code ReviewComment} (kể cả bình luận
     * của khách, V1:4374) và {@code UploadSession} (V1:4646) có FK {@code ON DELETE CASCADE} về version. {@code ShareLinkItem} và {@code GuestSubscription}
     * treo vào ASSET chứ không vào version — asset ở lại nên chúng sống; test cascade ghim cả hai nửa.
     *
     * <p>Trả {@code null} nếu hàng đã biến mất hoặc đổi trạng thái giữa lúc quét và lúc xoá — một lượt chạy
     * song song hoặc một thao tác của người dùng. Đó là trạng thái bình thường, không phải lỗi.
     */
    @Transactional
    public PurgedVersion deleteOne(String versionId, LocalDateTime cutoff) {
        ReviewVersion version = versionRepository.findAndLockById(versionId).orElse(null);
        if (version == null) {
            return null;
        }
        if (version.getDeletedAt() == null || !version.getDeletedAt().isBefore(cutoff)
                || versionRepository.isHeadOfAnyAsset(version.getId())) {
            log.info("F16 purge: bỏ qua version {} — đã được khôi phục hoặc vừa thành head sau lượt quét",
                    version.getId());
            return null;
        }
        String folderId = assetRepository.findById(version.getAssetId())
                .map(ReviewAsset::getFolderId)
                .orElse(null);

        boolean r2KeyShared = version.getR2Key() != null
                && versionRepository.countByR2KeyAndIdNot(version.getR2Key(), version.getId()) > 0;
        boolean thumbnailKeyShared = version.getThumbnailKey() != null
                && versionRepository.countByThumbnailKeyAndIdNot(version.getThumbnailKey(), version.getId()) > 0;
        boolean muxShared = version.getMuxPlaybackId() != null
                && versionRepository.countByMuxPlaybackIdAndIdNot(version.getMuxPlaybackId(), version.getId()) > 0;
        // AF C2: bản copy H6 chép nguyên previewKey của nguồn ⇒ cùng luật đếm tham chiếu với thumbnail.
        boolean previewKeyShared = version.getPreviewKey() != null
                && versionRepository.countByPreviewKeyAndIdNot(version.getPreviewKey(), version.getId()) > 0;

        // Chụp lại TRƯỚC khi xoá — sau lệnh delete thì không còn nguồn nào đọc ra các khoá này nữa.
        PurgedVersion purged = new PurgedVersion(
                version.getId(), version.getAssetId(), folderId,
                version.getMuxAssetId(), version.getR2Key(), version.getThumbnailKey(), version.getPreviewKey(),
                r2KeyShared, thumbnailKeyShared, previewKeyShared, muxShared);

        AUDIT_LOG.info("event=REVIEW_VERSION_PURGED versionId={} assetId={} workspaceId={} deletedAt={} "
                        + "r2KeyShared={} muxShared={}",
                version.getId(), version.getAssetId(), version.getWorkspaceId(), version.getDeletedAt(),
                r2KeyShared, muxShared);
        versionRepository.delete(version);
        if (muxShared && version.getMuxAssetId() != null) {
            versionRepository.flush();
            handOverMuxAsset(version.getMuxAssetId(), version.getMuxPlaybackId());
        }
        return purged;
    }

    private void handOverMuxAsset(String muxAssetId, String muxPlaybackId) {
        versionRepository.findFirstByMuxPlaybackIdAndMuxAssetIdIsNullOrderByCreatedAtAscIdAsc(muxPlaybackId)
                .ifPresentOrElse(
                        heir -> versionRepository.handOverMuxAsset(heir.getId(), muxAssetId),
                        () -> log.warn("F16 purge: Mux asset {} còn hàng khác dùng playback {} nhưng không hàng nào "
                                + "nhận được muxAssetId — webhook của asset này sẽ không khớp version nào",
                                muxAssetId, muxPlaybackId));
    }

    /**
     * Những gì một version để lại NGOÀI cơ sở dữ liệu, cộng hai id cha cần đánh dấu nếu việc dọn đó hỏng.
     *
     * @param muxAssetId         null với version IMAGE (F06 chốt phạm vi Mux "chỉ video") và với bản copy H6
     * @param r2Key              bản gốc trên R2
     * @param thumbnailKey       null nếu chưa từng sinh thumbnail
     * @param r2KeyShared        còn hàng version khác trỏ tới {@code r2Key} ⇒ không xoá object
     * @param thumbnailKeyShared còn hàng version khác trỏ tới {@code thumbnailKey} ⇒ không xoá object
     * @param previewKey         AF C2 — preview ảnh cho link khách tắt tải; null nếu chưa sinh / không phải ảnh
     * @param previewKeyShared   còn hàng version khác trỏ tới {@code previewKey} ⇒ không xoá object
     * @param muxShared          còn hàng version khác cùng {@code muxPlaybackId} ⇒ không xoá Mux asset
     *                           ({@code muxAssetId} đã được chuyển cho hàng đó)
     */
    public record PurgedVersion(String versionId,
                                String assetId,
                                String folderId,
                                String muxAssetId,
                                String r2Key,
                                String thumbnailKey,
                                String previewKey,
                                boolean r2KeyShared,
                                boolean thumbnailKeyShared,
                                boolean previewKeyShared,
                                boolean muxShared) {

        boolean deletesPreview() {
            return previewKey != null && !previewKeyShared;
        }

        boolean deletesMuxAsset() {
            return muxAssetId != null && !muxShared;
        }

        boolean deletesR2Object() {
            return r2Key != null && !r2KeyShared;
        }

        boolean deletesThumbnail() {
            return thumbnailKey != null && !thumbnailKeyShared;
        }
    }
}
