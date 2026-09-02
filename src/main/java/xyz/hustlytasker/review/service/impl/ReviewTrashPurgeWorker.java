package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;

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
 * {@code muxAssetId}/{@code r2Key} của nó. Phải chụp lại TRƯỚC khi xoá, trong cùng transaction.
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
     * <p><b>Cascade đi kèm, đã biết và đã chấp nhận (D9.2):</b> {@code ReviewComment} (kể cả bình luận
     * của khách), {@code ShareLinkItem}, {@code GuestSubscription} và {@code UploadSession} đều có FK
     * {@code ON DELETE CASCADE} về đây. Không có gì trong method này ngăn được điều đó — nó là hợp
     * đồng của schema, và một test bắt buộc của Giai đoạn E ghim nó lại đúng vì thế.
     *
     * <p>Trả {@code null} nếu hàng đã biến mất giữa lúc quét và lúc xoá — một lượt chạy song song hoặc
     * một thao tác của người dùng. Đó là trạng thái bình thường, không phải lỗi.
     */
    @Transactional
    public PurgedVersion deleteOne(String versionId) {
        ReviewVersion version = versionRepository.findById(versionId).orElse(null);
        if (version == null) {
            return null;
        }
        String folderId = assetRepository.findById(version.getAssetId())
                .map(ReviewAsset::getFolderId)
                .orElse(null);

        // Chụp lại TRƯỚC khi xoá — sau lệnh delete thì không còn nguồn nào đọc ra hai khoá này nữa.
        PurgedVersion purged = new PurgedVersion(
                version.getId(), version.getAssetId(), folderId,
                version.getMuxAssetId(), version.getR2Key(), version.getThumbnailKey());

        AUDIT_LOG.info("event=REVIEW_VERSION_PURGED versionId={} assetId={} workspaceId={} deletedAt={}",
                version.getId(), version.getAssetId(), version.getWorkspaceId(), version.getDeletedAt());
        versionRepository.delete(version);
        return purged;
    }

    /**
     * Những gì một version để lại NGOÀI cơ sở dữ liệu, cộng hai id cha cần đánh dấu nếu việc dọn đó hỏng.
     *
     * @param muxAssetId  null với version IMAGE (F06 chốt phạm vi Mux "chỉ video")
     * @param r2Key       bản gốc trên R2
     * @param thumbnailKey null nếu chưa từng sinh thumbnail
     */
    public record PurgedVersion(String versionId,
                                String assetId,
                                String folderId,
                                String muxAssetId,
                                String r2Key,
                                String thumbnailKey) {
    }
}
