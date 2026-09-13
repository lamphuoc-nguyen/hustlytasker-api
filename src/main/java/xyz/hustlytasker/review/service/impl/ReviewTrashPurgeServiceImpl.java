package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.MuxService;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.ReviewTrashPurgeService;
import xyz.hustlytasker.review.service.impl.ReviewTrashPurgeWorker.PurgedVersion;
import xyz.hustlytasker.review.storage.R2Storage;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * F16 D9 — xem {@link ReviewTrashPurgeService} cho lý do sweep này chạy dry-run vĩnh viễn và vì sao nó
 * quét theo version.
 *
 * <p><b>Không có {@code @Transactional} ở mức lượt quét, và đó là bắt buộc chứ không phải sở thích.</b>
 * Một transaction bao cả lượt sẽ (a) làm một hàng hỏng cuốn theo mọi hàng đã xoá thành công trong lượt
 * đó, và (b) khiến "sau khi commit" không tồn tại cho tới tận cuối lượt, tức mọi lời gọi Mux/R2 sẽ nằm
 * TRONG transaction — đúng thứ D9.1 cấm. Transaction thật nằm ở
 * {@link ReviewTrashPurgeWorker#deleteOne}, mỗi hàng một cái, đúng khuôn
 * {@code WorkspaceHardDeleteScheduler} mà mọi janitor từ đó tới nay đều dẫn lại.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewTrashPurgeServiceImpl implements ReviewTrashPurgeService {

    private final ReviewProperties properties;
    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;
    private final ReviewFolderRepository folderRepository;
    private final ReviewCommentRepository commentRepository;
    private final ReviewTrashPurgeWorker worker;
    private final MuxService muxService;
    private final R2Storage r2Storage;
    /** F05 A9 — cửa sổ 30 ngày không test được nếu phải chờ 30 ngày thật. */
    private final Clock clock;

    @Override
    public PurgeReport purgeExpiredTrash(PurgeMode mode) {
        ReviewProperties.Purge config = properties.getPurge();
        // D3: pin UTC ở CẢ HAI nửa. `zone = "UTC"` trên @Scheduled ghim giờ nổ; câu này ghim phép trừ
        // ngày. Ghim mỗi cái đầu là nửa vời — minusDays() sẽ vẫn chạy trên múi giờ mặc định của JVM.
        LocalDateTime cutoff = LocalDateTime.now(clock.withZone(ZoneOffset.UTC))
                .minusDays(config.getTrashRetentionDays());

        List<ReviewVersion> candidates = versionRepository.findPurgeCandidates(
                cutoff, PageRequest.of(0, config.getBatchSize()));
        List<String> candidateIds = candidates.stream().map(ReviewVersion::getId).toList();

        long commentsAtRisk = candidateIds.isEmpty() ? 0L : commentRepository.countByVersionIdIn(candidateIds);
        long heldByHeadGuard = versionRepository.countPurgeCandidatesHeldByHeadGuard(cutoff);
        long assetsPastWindow = assetRepository.countByDeletedAtIsNotNullAndDeletedAtBefore(cutoff);
        long foldersPastWindow = folderRepository.countByDeletedAtIsNotNullAndDeletedAtBefore(cutoff);

        if (mode == PurgeMode.DRY_RUN) {
            long sharedR2Kept = candidateIds.isEmpty() ? 0L : versionRepository.countSharingR2KeyAmong(candidateIds);
            long sharedMuxKept = candidateIds.isEmpty() ? 0L
                    : versionRepository.countSharingMuxPlaybackAmong(candidateIds);
            logDryRun(config, candidates.size(), commentsAtRisk, heldByHeadGuard,
                    assetsPastWindow, foldersPastWindow, sharedR2Kept, sharedMuxKept);
            return new PurgeReport(candidates.size(), commentsAtRisk, heldByHeadGuard,
                    assetsPastWindow, foldersPastWindow, 0, 0, sharedR2Kept, sharedMuxKept, 0);
        }

        int deleted = 0;
        int externalFailures = 0;
        int sharedR2Kept = 0;
        int sharedMuxKept = 0;
        int skippedRaced = 0;
        for (ReviewVersion candidate : candidates) {
            PurgedVersion purged;
            try {
                // Transaction của riêng hàng này. Khi lời gọi trả về, nó đã COMMIT — đó chính là cái
                // mốc "after commit" mà D9.1 yêu cầu, chứ không phải một quy ước đặt tên.
                purged = worker.deleteOne(candidate.getId(), cutoff);
            } catch (RuntimeException e) {
                log.error("F16 purge: không xoá được version {}", candidate.getId(), e);
                continue;
            }
            if (purged == null) {
                // RV H1: hàng biến mất, được khôi phục hoặc vừa thành head giữa lúc quét và lúc xoá.
                skippedRaced++;
                continue;
            }
            deleted++;
            if (purged.r2KeyShared()) {
                sharedR2Kept++;
            }
            if (purged.muxShared()) {
                sharedMuxKept++;
            }
            if (!cleanUpExternals(purged)) {
                externalFailures++;
            }
        }

        log.warn("F16 purge (EXECUTE): đã xoá {} version, {} lượt dọn media sau commit thất bại "
                        + "(cha đã được đánh orphanedFromPurge); giữ lại media dùng chung: {} object R2, {} Mux asset; "
                        + "bỏ qua {} hàng đổi trạng thái sau lượt quét",
                deleted, externalFailures, sharedR2Kept, sharedMuxKept, skippedRaced);
        return new PurgeReport(candidates.size(), commentsAtRisk, heldByHeadGuard,
                assetsPastWindow, foldersPastWindow, deleted, externalFailures,
                sharedR2Kept, sharedMuxKept, skippedRaced);
    }

    /**
     * Dọn media SAU khi hàng đã commit (D9.1).
     *
     * <p><b>Chiều hỏng ở đây là chiều đã chọn.</b> Đặt việc này trước/trong transaction thì một lỗi
     * mạng của Mux sẽ rollback lệnh xoá hàng, và ta có "hàng còn đó, media đã mất" — không dựng lại
     * được. Đặt sau commit thì lỗi cho ra "media mồ côi": hàng đã sạch, file thừa còn nằm lại, và
     * <b>có ai đó biết chỗ</b> nhờ hai cột {@code orphanedFromPurge}. Một cái cần dọn tay, cái kia là
     * mất dữ liệu.
     *
     * <p>RV H1: object còn hàng version khác dùng chung (bản copy H6) thì KHÔNG xoá — worker đã đếm tham chiếu
     * trong transaction xoá.
     *
     * <p>Đánh dấu CẢ asset lẫn folder: purge chạy theo version nên cả hai cha đều ở lại, và cả hai cột
     * đó tồn tại trong baseline từ hệ cũ mà <b>chưa dòng code nào từng ghi vào</b> — đây là lần đầu.
     *
     * @return {@code true} nếu dọn sạch, {@code false} nếu còn media mồ côi
     */
    private boolean cleanUpExternals(PurgedVersion purged) {
        try {
            if (purged.deletesMuxAsset()) {
                muxService.deleteAsset(purged.muxAssetId());
            }
            if (purged.deletesR2Object()) {
                r2Storage.deleteObject(purged.r2Key());
            }
            if (purged.deletesThumbnail()) {
                r2Storage.deleteObject(purged.thumbnailKey());
            }
            if (purged.deletesPreview()) {
                r2Storage.deleteObject(purged.previewKey());
            }
            return true;
        } catch (RuntimeException e) {
            log.error("F16 purge: hàng version {} đã xoá xong nhưng dọn Mux/R2 hỏng — media mồ côi "
                            + "(muxAssetId={}, r2Key={})",
                    purged.versionId(), purged.muxAssetId(), purged.r2Key(), e);
            markOrphaned(purged);
            return false;
        }
    }

    /** Không được để một lỗi khi ĐÁNH DẤU làm hỏng cả lượt — dòng log ở trên đã là bằng chứng rồi. */
    private void markOrphaned(PurgedVersion purged) {
        try {
            assetRepository.markOrphanedFromPurge(purged.assetId());
            if (purged.folderId() != null) {
                folderRepository.markOrphanedFromPurge(purged.folderId());
            }
        } catch (RuntimeException e) {
            log.error("F16 purge: không đánh được orphanedFromPurge cho asset {}", purged.assetId(), e);
        }
    }

    /**
     * Dòng log NÀY là toàn bộ sản phẩm của chế độ dry-run — không có response HTTP nào (D1), không có
     * hàng nào đổi. Nó cũng là thứ khép lại hai mục còn treo: <b>N14</b> (phân bố {@code deletedAt}
     * thật, hỏi được mà không cần chuỗi kết nối Neon) và <b>H18</b> (asset/folder soft-delete không ai
     * dọn). Vì thế log ở mức {@code INFO} kể cả khi mọi con số bằng 0: "đã quét, không có gì" và
     * "chưa từng chạy" là hai chuyện khác nhau.
     */
    private void logDryRun(ReviewProperties.Purge config, int candidates, long commentsAtRisk,
                           long heldByHeadGuard, long assetsPastWindow, long foldersPastWindow,
                           long sharedR2Kept, long sharedMuxKept) {
        log.info("F16 purge (DRY-RUN, KHÔNG xoá gì — H16): {} version quá {} ngày sẽ bị xoá, "
                        + "kéo theo {} ReviewComment (mất mát đã chấp nhận, D9.2); "
                        + "{} version quá hạn được GIỮ LẠI vì vẫn là currentVersionId của asset; "
                        + "RV H1: {} ứng viên dùng chung object R2 và {} dùng chung Mux với hàng khác (media giữ lại); "
                        + "ngoài tầm quét theo-version: {} ReviewAsset và {} ReviewFolder đã soft-delete "
                        + "quá hạn mà không sweep nào dọn (H18)",
                candidates, config.getTrashRetentionDays(), commentsAtRisk,
                heldByHeadGuard, sharedR2Kept, sharedMuxKept, assetsPastWindow, foldersPastWindow);
    }
}
