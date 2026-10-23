package xyz.hustlytasker.review.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Mọi chuyển trạng thái của {@link ReviewVersion} đi qua một CAS ở đây, không bao giờ qua
 * đọc-rồi-{@code save()}. Khuôn lấy từ {@code TaskRepository.casClaim} của F05: điều kiện "trạng thái
 * hiện tại đang là X" nằm TRONG câu {@code WHERE}, và số dòng update được là câu trả lời —
 * {@code 0 dòng} nghĩa là có người khác đã đổi dưới chân mình, phải trả CONFLICT chứ không được ghi đè.
 *
 * <p><b>Vì sao enum đi vào câu query bằng THAM SỐ chứ không phải hằng viết thẳng</b> (phát hiện
 * 2026-08-24, khi 4 test đầu tiên chạm tới CAS đều trả 500): {@code pipelineStatus} là enum native của
 * Postgres, ánh xạ bằng {@code @JdbcTypeCode(NAMED_ENUM)}. Viết hằng vào JPQL kiểu
 * {@code v.pipelineStatus = xyz...ReviewPipelineStatus.UPLOADING} khiến Hibernate sinh ra một phép cast
 * sang kiểu tên <i>viết thường</i> {@code reviewpipelinestatus}, trong khi kiểu thật trong DB là
 * {@code "ReviewPipelineStatus"} — và Postgres phân biệt hoa thường cho tên kiểu đã trích dẫn:
 * {@code ERROR: type "reviewpipelinestatus" does not exist}. Truyền qua tham số thì Hibernate suy kiểu
 * từ chính thuộc tính được so sánh và bind đúng. <b>Đừng "dọn dẹp" chỗ này trở lại thành hằng.</b>
 *
 * <p>Các method {@code default} bên dưới giữ nguyên ngữ nghĩa từng transition (edge1, edge2, ...) để
 * service không phải tự nhớ cặp trạng thái nào hợp lệ; chúng gọi qua proxy nên vẫn là câu JPQL thật.
 */
@Repository
public interface ReviewVersionRepository extends JpaRepository<ReviewVersion, String> {

    Optional<ReviewVersion> findByIdAndDeletedAtIsNull(String id);

    Optional<ReviewVersion> findByMuxAssetId(String muxAssetId);

    /**
     * Số version kế tiếp của một asset. Gọi dưới khoá bi quan trên hàng asset (xem
     * {@code ReviewAssetRepository.findAndLockById}) nên {@code MAX+1} là an toàn, không cần retry.
     */
    @Query("SELECT COALESCE(MAX(v.versionNumber), 0) FROM ReviewVersion v WHERE v.assetId = :assetId")
    int currentMaxVersionNumber(@Param("assetId") String assetId);

    // ---- CAS nền: một câu query, nhiều transition ------------------------------------------------

    // @Transactional nằm ở ĐÂY chứ không chỉ ở service — cùng lý do TaskRepository đã ghi cho casClaim
    // của F05: query @Modifying bắt buộc chạy trong transaction ghi, mà ReviewUploadJanitor gọi
    // casFailed từ một method @Scheduled không có transaction nào. Thiếu annotation này thì mỗi lượt
    // cron ném TransactionRequiredException, bị đúng cái try/catch per-item nuốt mất, và janitor
    // "chạy xanh" mà không dọn được hàng nào. Propagation mặc định REQUIRED nên service đã
    // @Transactional vẫn join transaction cũ y như trước.

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.pipelineStatus = :target
             WHERE v.id = :id
               AND v.pipelineStatus = :expected
            """)
    int casPipelineStatus(@Param("id") String id,
                          @Param("expected") ReviewPipelineStatus expected,
                          @Param("target") ReviewPipelineStatus target);

    /** edge1: UPLOADING → UPLOADED, claim atomic trước khi gọi R2 finalize (#20). */
    default int casClaimUploaded(String id) {
        return casPipelineStatus(id, ReviewPipelineStatus.UPLOADING, ReviewPipelineStatus.UPLOADED);
    }

    /**
     * edge2: UPLOADED → UPLOADING. Transition dễ bỏ sót nhất của cả F06 (#22).
     *
     * <p>Nó tồn tại vì {@code completeUpload} claim atomic TRƯỚC khi gọi R2 finalize. Finalize lỗi mà
     * không trả state về thì version kẹt vĩnh viễn ở UPLOADED: client đã mất quyền retry (claim chỉ
     * chạy từ UPLOADING) và không đường code nào finalize lại được. Bỏ nó đi thì janitor
     * {@code reconcileStuckUploadedVersion} sẽ có việc để làm mỗi ngày.
     */
    default int revertFinalizeClaim(String id) {
        return casPipelineStatus(id, ReviewPipelineStatus.UPLOADED, ReviewPipelineStatus.UPLOADING);
    }

    // ---- CAS có ghi thêm dữ liệu -----------------------------------------------------------------

    /** edge4: UPLOADED → PROCESSING (VIDEO). */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.pipelineStatus = :target,
                   v.uploadedAt = :uploadedAt
             WHERE v.id = :id
               AND v.pipelineStatus = :expected
            """)
    int casStartProcessing(@Param("id") String id,
                           @Param("expected") ReviewPipelineStatus expected,
                           @Param("target") ReviewPipelineStatus target,
                           @Param("uploadedAt") LocalDateTime uploadedAt);

    default int casStartProcessing(String id, LocalDateTime uploadedAt) {
        return casStartProcessing(id, ReviewPipelineStatus.UPLOADED, ReviewPipelineStatus.PROCESSING, uploadedAt);
    }

    /** edge3: UPLOADED → READY thẳng, dành cho IMAGE (không đi qua Mux). */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.pipelineStatus = :target,
                   v.reviewState = :reviewState,
                   v.uploadedAt = :uploadedAt,
                   v.readyAt = :readyAt
             WHERE v.id = :id
               AND v.pipelineStatus = :expected
            """)
    int casImageReady(@Param("id") String id,
                      @Param("expected") ReviewPipelineStatus expected,
                      @Param("target") ReviewPipelineStatus target,
                      @Param("reviewState") ReviewState reviewState,
                      @Param("uploadedAt") LocalDateTime uploadedAt,
                      @Param("readyAt") LocalDateTime readyAt);

    default int casImageReady(String id, ReviewState reviewState, LocalDateTime uploadedAt, LocalDateTime readyAt) {
        return casImageReady(id, ReviewPipelineStatus.UPLOADED, ReviewPipelineStatus.READY,
                reviewState, uploadedAt, readyAt);
    }

    /**
     * Lưu muxAssetId sau khi tạo asset trên Mux (#38).
     *
     * <p>Guard {@code muxAssetId IS NULL} là chủ đích: nếu listener chạy lại (sự kiện bền của Modulith
     * có retry) sau khi Mux đã tạo asset lần trước, ta KHÔNG được đè id mới lên id cũ — id cũ mới là
     * cái Mux nhắc tới trong webhook, và cột này có UNIQUE index.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.muxAssetId = :muxAssetId
             WHERE v.id = :id
               AND v.pipelineStatus = :expected
               AND v.muxAssetId IS NULL
            """)
    int attachMuxAsset(@Param("id") String id,
                       @Param("expected") ReviewPipelineStatus expected,
                       @Param("muxAssetId") String muxAssetId);

    default int attachMuxAsset(String id, String muxAssetId) {
        return attachMuxAsset(id, ReviewPipelineStatus.PROCESSING, muxAssetId);
    }

    /** edge5: PROCESSING → READY từ webhook video.asset.ready (#47). */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.pipelineStatus = :target,
                   v.reviewState = :reviewState,
                   v.muxPlaybackId = :playbackId,
                   v.readyAt = :readyAt,
                   v.durationMs = :durationMs,
                   v.width = :width,
                   v.height = :height,
                   v.fpsNumerator = :fpsNumerator,
                   v.fpsDenominator = :fpsDenominator,
                   v.videoCodec = :videoCodec,
                   v.audioCodec = :audioCodec
             WHERE v.id = :id
               AND v.pipelineStatus = :expected
            """)
    int casMuxReady(@Param("id") String id,
                    @Param("expected") ReviewPipelineStatus expected,
                    @Param("target") ReviewPipelineStatus target,
                    @Param("reviewState") ReviewState reviewState,
                    @Param("playbackId") String playbackId,
                    @Param("readyAt") LocalDateTime readyAt,
                    @Param("durationMs") Integer durationMs,
                    @Param("width") Integer width,
                    @Param("height") Integer height,
                    @Param("fpsNumerator") Integer fpsNumerator,
                    @Param("fpsDenominator") Integer fpsDenominator,
                    @Param("videoCodec") String videoCodec,
                    @Param("audioCodec") String audioCodec);

    default int casMuxReady(String id,
                            ReviewState reviewState,
                            String playbackId,
                            LocalDateTime readyAt,
                            Integer durationMs,
                            Integer width,
                            Integer height,
                            Integer fpsNumerator,
                            Integer fpsDenominator,
                            String videoCodec,
                            String audioCodec) {
        return casMuxReady(id, ReviewPipelineStatus.PROCESSING, ReviewPipelineStatus.READY, reviewState,
                playbackId, readyAt, durationMs, width, height, fpsNumerator, fpsDenominator, videoCodec, audioCodec);
    }

    /**
     * edge6/7/8: bất kỳ trạng thái chưa terminal nào → FAILED.
     *
     * <p>Loại trừ theo tập trạng thái thay vì chỉ một trạng thái nguồn: đường vào FAILED có tới 4
     * (magic-bytes sai, Mux errored, user abort, 2 janitor) và chúng không chia sẻ trạng thái nguồn.
     * Chặn READY là bắt buộc — một video đã xem được không được phép bị một webhook đến muộn đánh hỏng.
     *
     * <p><b>OC C1 (N51):</b> ghi {@code updatedAt = now} — câu UPDATE JPQL bỏ qua auditing, mà janitor dọn version FAILED
     * đếm {@code failed-retention-days} từ chính cột này. Thiếu nó, version tạo 10 ngày trước vừa hỏng hôm nay bị dọn ngay.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.pipelineStatus = :target,
                   v.errorMessage = :errorMessage,
                   v.updatedAt = :now
             WHERE v.id = :id
               AND v.pipelineStatus NOT IN :terminalStatuses
            """)
    int casFailed(@Param("id") String id,
                  @Param("target") ReviewPipelineStatus target,
                  @Param("terminalStatuses") Collection<ReviewPipelineStatus> terminalStatuses,
                  @Param("errorMessage") String errorMessage,
                  @Param("now") LocalDateTime now);

    default int casFailed(String id, String errorMessage, LocalDateTime now) {
        return casFailed(id, ReviewPipelineStatus.FAILED,
                List.of(ReviewPipelineStatus.READY, ReviewPipelineStatus.FAILED), errorMessage, now);
    }

    /**
     * OC C1 (N51 · Q-OC-9) — version FAILED còn sống, hỏng trước {@code cutoff}, cũ nhất trước. Janitor xoá mềm từng cái
     * trong transaction riêng; {@code limit} chặn một lượt nạp cả bảng.
     */
    @CrossWorkspaceQuery("Cron quét toàn hệ thống — janitor không có workspace nào để scope theo")
    @Query("""
            SELECT v FROM ReviewVersion v
             WHERE v.pipelineStatus = :status
               AND v.deletedAt IS NULL AND v.updatedAt < :cutoff
             ORDER BY v.updatedAt
            """)
    List<ReviewVersion> findByStatusUpdatedBefore(@Param("status") ReviewPipelineStatus status,
                                                  @Param("cutoff") LocalDateTime cutoff, Limit limit);

    @CrossWorkspaceQuery("Cron quét toàn hệ thống — janitor C1 dọn FAILED quá hạn, không có workspace nào để scope theo")
    default List<ReviewVersion> findExpiredFailed(LocalDateTime cutoff, Limit limit) {
        return findByStatusUpdatedBefore(ReviewPipelineStatus.FAILED, cutoff, limit);
    }

    // ---- CAS reviewState (F08 C3) ------------------------------------------------------------

    /**
     * msg#44/#47: khách bấm Approve / Request changes ⇒ lật {@code reviewState}. CAS trên trạng thái
     * HIỆN TẠI chứ không trên id đơn thuần — {@code 0 dòng} nghĩa là có người (khách khác đang mở
     * cùng link, hoặc listener backup) vừa đổi dưới chân, và câu trả lời đúng là 409
     * {@code GUEST_DECISION_RACE_LOST}, không phải ghi đè.
     *
     * <p>Trường hợp "đã đúng đích rồi" KHÔNG đi qua đây: nó được chặn TRƯỚC ở service và trả 200
     * no-op (msg#46, double-click safe). Nếu để nó rơi xuống CAS thì {@code expected == target} sẽ
     * update 1 dòng và sinh thêm một {@code ReviewActivity} cho một cú bấm không đổi gì cả.
     *
     * <p>{@code pipelineStatus = READY} nằm trong WHERE thay vì chỉ kiểm ở Java: một webhook Mux đến
     * muộn có thể đổi pipelineStatus giữa lúc service đọc và lúc nó ghi.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.reviewState = :target
             WHERE v.id = :id
               AND v.reviewState = :expected
               AND v.pipelineStatus = :readyStatus
            """)
    int casReviewState(@Param("id") String id,
                       @Param("expected") ReviewState expected,
                       @Param("target") ReviewState target,
                       @Param("readyStatus") ReviewPipelineStatus readyStatus);

    default int casReviewState(String id, ReviewState expected, ReviewState target) {
        return casReviewState(id, expected, target, ReviewPipelineStatus.READY);
    }

    /**
     * F08 B6 — mọi bản còn sống của một asset, mới nhất trước (đúng thứ tự board của khách hiển thị).
     * {@code workspaceId} trong WHERE vì {@link ReviewVersion} là {@code WorkspaceScopedEntity} và
     * đây là câu đọc nhiều dòng — xem {@code WorkspaceScopedRepositoryTest}.
     */
    List<ReviewVersion> findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(
            String workspaceId, String assetId);

    /**
     * {@code GET /tasks/{taskId}/review-asset} — version SỐNG tạo gần nhất trên MỌI asset sống của task (caller truyền
     * {@code Limit.of(1)}).
     *
     * <p>Chọn theo version chứ KHÔNG "asset tạo gần nhất rồi version cao nhất của nó" (cách cũ, sửa 2026-09-12): một lượt
     * upload bỏ dở trên file mới (đóng tab ⇒ nằm {@code UPLOADING} tới khi janitor F1 dọn, tới ~25h) che mất video vừa nộp
     * xong nếu video đó thành version mới của một asset CŨ hơn cùng tên — thẻ Review video kẹt "Uploading…".
     */
    @Query("""
            SELECT v FROM ReviewVersion v
            WHERE v.workspaceId = :workspaceId AND v.deletedAt IS NULL
              AND EXISTS (SELECT 1 FROM ReviewAsset a
                          WHERE a.id = v.assetId AND a.workspaceId = :workspaceId
                            AND a.taskId = :taskId AND a.deletedAt IS NULL)
            ORDER BY v.createdAt DESC, v.id DESC
            """)
    List<ReviewVersion> findLatestLiveForTask(@Param("workspaceId") String workspaceId,
                                              @Param("taskId") String taskId,
                                              Limit limit);

    /**
     * VX-OUTPUTS-001 — the same rule as {@link #findLatestLiveForTask}, narrowed to ONE of the task's outputs: a task
     * can carry several separate deliverables (a main video and its opening clips), and opening one of them must not
     * land on whichever was uploaded last across all of them. The taskId stays in the query so an assetId from another
     * task can't be read through a task the caller does have.
     */
    @Query("""
            SELECT v FROM ReviewVersion v
            WHERE v.workspaceId = :workspaceId AND v.deletedAt IS NULL AND v.assetId = :assetId
              AND EXISTS (SELECT 1 FROM ReviewAsset a
                          WHERE a.id = :assetId AND a.workspaceId = :workspaceId
                            AND a.taskId = :taskId AND a.deletedAt IS NULL)
            ORDER BY v.createdAt DESC, v.id DESC
            """)
    List<ReviewVersion> findLatestLiveForTaskAsset(@Param("workspaceId") String workspaceId,
                                                   @Param("taskId") String taskId,
                                                   @Param("assetId") String assetId,
                                                   Limit limit);

    /** Janitor F2 (edge7): version kẹt ở UPLOADED quá lâu vì không ai gọi được driveCompletion. */
    @CrossWorkspaceQuery("Cron quét toàn hệ thống — janitor không có workspace nào để scope theo")
    List<ReviewVersion> findByPipelineStatusAndUpdatedAtBefore(ReviewPipelineStatus status, LocalDateTime before);

    /**
     * F09 E3 — mọi version READY của một tập asset đã được scope-check bởi caller ({@code portal}).
     * {@code workspaceId} nằm trong tên method dù {@code assetId} đã lọc gián tiếp qua asset — cùng lý
     * do {@code findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc} ở trên đã có nó:
     * đây là câu đọc nhiều dòng trên một {@code WorkspaceScopedEntity} ({@code WorkspaceScopedRepositoryTest}).
     */
    List<ReviewVersion> findByWorkspaceIdInAndAssetIdInAndPipelineStatusAndDeletedAtIsNull(
            Collection<String> workspaceIds, Collection<String> assetIds, ReviewPipelineStatus pipelineStatus);

    // ---- F16 D9.3 — quét ứng viên purge (DRY-RUN, xem ReviewTrashPurgeService) -------------------

    /**
     * F16 D9.3 — version đã soft-delete quá cửa sổ trash, <b>trừ bản đang là head của asset nó</b>.
     *
     * <p><b>Vì sao quét theo VERSION chứ không theo asset/folder</b> (D9.3, chốt trên bằng chứng chứ
     * không phải sở thích): {@code orphanedFromPurge} là cột của {@code ReviewAsset}/
     * {@code ReviewFolder} chứ KHÔNG phải của {@code ReviewVersion} — hai cột đó chỉ có nghĩa nếu thứ
     * bị purge là con của chúng và bản thân chúng ở lại. Hệ cũ purge theo version; F16 theo cùng
     * workflow đó.
     *
     * <p><b>Vế {@code NOT EXISTS} là VÁ LỖ HỔNG CỦA THIẾT KẾ CŨ, không phải kế thừa nó.</b>
     * {@code ReviewAsset_currentVersionId_fkey} là {@code ON DELETE SET NULL}: xoá bản đang được trỏ
     * tới sẽ <b>THÀNH CÔNG</b> và âm thầm để {@code currentVersionId = NULL}, chứ không bị DB từ chối.
     * Không có vế này thì một asset còn sống mất con trỏ head mà không có lỗi nào được ném ra. Trường
     * hợp xảy ra thật: soft-delete head version rồi không upload bản mới nào.
     *
     * <p>Trần {@code Pageable} (batchSize) do caller truyền — một lượt purge không được phép nạp cả
     * bảng vào RAM, và sequence của diagram cũng vẽ {@code purgeExpiredTrash(batchSize)}.
     */
    @CrossWorkspaceQuery("Cron purge quét toàn hệ thống — không có workspace nào để scope theo")
    @Query("SELECT v FROM ReviewVersion v " +
            "WHERE v.deletedAt IS NOT NULL AND v.deletedAt < :cutoff " +
            "AND NOT EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.currentVersionId = v.id) " +
            "ORDER BY v.deletedAt ASC")
    List<ReviewVersion> findPurgeCandidates(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);

    /**
     * F16 D9.3 — số version quá hạn bị chính vế head-guard ở trên GIỮ LẠI.
     *
     * <p>Tồn tại để dry-run nói được "đã bỏ qua N bản vì chúng vẫn là head". Không có con số này thì
     * guard kia là một điều kiện im lặng, và cách duy nhất biết nó có bao giờ khớp hay không là đọc code.
     */
    @CrossWorkspaceQuery("Cron purge quét toàn hệ thống — không có workspace nào để scope theo")
    @Query("SELECT count(v) FROM ReviewVersion v " +
            "WHERE v.deletedAt IS NOT NULL AND v.deletedAt < :cutoff " +
            "AND EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.currentVersionId = v.id)")
    long countPurgeCandidatesHeldByHeadGuard(@Param("cutoff") LocalDateTime cutoff);

    // ── BG4 (D-BG-5) · purge theo bucket cửa sổ gói ────────────────────────────────────────────────────────────────
    //
    // Cửa sổ phải nằm TRONG câu truy vấn (BG-4): lọc sau trong Java thì 200 hàng cũ nhất có thể toàn hàng Scale còn hạn
    // và hàng Studio quá hạn phía sau không bao giờ tới lượt. Chủ của cửa sổ là Profile (gói gắn vào profile), đi qua
    // Workspace.profileId — JPQL theo tên entity, `review` không import lớp nào của `billing`.

    /** Ứng viên purge của các workspace thuộc {@code profileIds} (một bucket cửa sổ), cùng ba điều kiện của {@link #findPurgeCandidates}. */
    @CrossWorkspaceQuery("Cron purge quét theo bucket gói — nhiều workspace của nhiều profile trong một câu, không có workspace nào để scope theo")
    @Query("SELECT v FROM ReviewVersion v " +
            "WHERE v.deletedAt IS NOT NULL AND v.deletedAt < :cutoff " +
            "AND NOT EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.currentVersionId = v.id) " +
            "AND EXISTS (SELECT 1 FROM Workspace w WHERE w.id = v.workspaceId AND w.profileId IN :profileIds) " +
            "ORDER BY v.deletedAt ASC")
    List<ReviewVersion> findPurgeCandidatesForProfiles(@Param("cutoff") LocalDateTime cutoff,
                                                       @Param("profileIds") Collection<String> profileIds, Pageable pageable);

    /** Ứng viên purge của các workspace KHÔNG thuộc profile nào trong {@code profileIds} (bucket mặc định: không gói, hoặc profileId null). */
    @CrossWorkspaceQuery("Cron purge bucket mặc định — phần bù của tập profile có gói, quét toàn hệ thống có chủ ý")
    @Query("SELECT v FROM ReviewVersion v " +
            "WHERE v.deletedAt IS NOT NULL AND v.deletedAt < :cutoff " +
            "AND NOT EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.currentVersionId = v.id) " +
            "AND NOT EXISTS (SELECT 1 FROM Workspace w WHERE w.id = v.workspaceId AND w.profileId IN :profileIds) " +
            "ORDER BY v.deletedAt ASC")
    List<ReviewVersion> findPurgeCandidatesOutsideProfiles(@Param("cutoff") LocalDateTime cutoff,
                                                           @Param("profileIds") Collection<String> profileIds, Pageable pageable);

    /** Vế head-guard của {@link #findPurgeCandidatesForProfiles} — cho dry-run nói "đã bỏ qua N bản vì là head" đúng từng bucket. */
    @CrossWorkspaceQuery("Cron purge quét theo bucket gói — đếm toàn hệ thống trong bucket")
    @Query("SELECT count(v) FROM ReviewVersion v " +
            "WHERE v.deletedAt IS NOT NULL AND v.deletedAt < :cutoff " +
            "AND EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.currentVersionId = v.id) " +
            "AND EXISTS (SELECT 1 FROM Workspace w WHERE w.id = v.workspaceId AND w.profileId IN :profileIds)")
    long countPurgeCandidatesHeldByHeadGuardForProfiles(@Param("cutoff") LocalDateTime cutoff,
                                                        @Param("profileIds") Collection<String> profileIds);

    /** Như trên cho bucket mặc định. */
    @CrossWorkspaceQuery("Cron purge bucket mặc định — đếm toàn hệ thống ngoài tập profile có gói")
    @Query("SELECT count(v) FROM ReviewVersion v " +
            "WHERE v.deletedAt IS NOT NULL AND v.deletedAt < :cutoff " +
            "AND EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.currentVersionId = v.id) " +
            "AND NOT EXISTS (SELECT 1 FROM Workspace w WHERE w.id = v.workspaceId AND w.profileId IN :profileIds)")
    long countPurgeCandidatesHeldByHeadGuardOutsideProfiles(@Param("cutoff") LocalDateTime cutoff,
                                                            @Param("profileIds") Collection<String> profileIds);

    // ── RV Giai đoạn H1 · purge đếm tham chiếu (RV-10) + kiểm lại dưới khoá (RV-26) ─────────────────────

    /** H1 — khoá hàng version trước khi kiểm lại rồi xoá. Khuôn {@code ReviewAssetRepository.findAndLockById}. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT v FROM ReviewVersion v WHERE v.id = :id")
    Optional<ReviewVersion> findAndLockById(@Param("id") String id);

    /** H1 — vế head-guard của {@link #findPurgeCandidates}, kiểm lại cho đúng một hàng dưới khoá. */
    @Query("SELECT CASE WHEN count(a) > 0 THEN true ELSE false END FROM ReviewAsset a WHERE a.currentVersionId = :versionId")
    boolean isHeadOfAnyAsset(@Param("versionId") String versionId);

    /**
     * H1 — số hàng version KHÁC (sống hay trong thùng rác) còn trỏ tới cùng object R2. Từ copy H6, bản copy mang nguyên
     * {@code r2Key} của nguồn ({@code reviews/{ws}/{asset}/{version}/…} — id của NGUỒN), nên không suy được chủ sở hữu từ
     * key hay từ workspace.
     */
    @CrossWorkspaceQuery("H1 — đếm tham chiếu media: không suy chủ sở hữu object từ key hay workspace")
    long countByR2KeyAndIdNot(String r2Key, String id);

    /** H1 — như {@link #countByR2KeyAndIdNot}, cho thumbnail. */
    @CrossWorkspaceQuery("H1 — đếm tham chiếu media: không suy chủ sở hữu object từ key hay workspace")
    long countByThumbnailKeyAndIdNot(String thumbnailKey, String id);

    /** AF C2 — như {@link #countByThumbnailKeyAndIdNot}, cho preview ảnh: bản copy H6 chép nguyên {@code previewKey} của nguồn. */
    @CrossWorkspaceQuery("H1 — đếm tham chiếu media: không suy chủ sở hữu object từ key hay workspace")
    long countByPreviewKeyAndIdNot(String previewKey, String id);

    /**
     * AF C2 (N45 (2)) — gắn preview vừa sinh. Chỉ khi CHƯA có kết luận nào (cả hai cột preview NULL): hai lượt sinh cùng version
     * (lượt nộp lúc complete + janitor/lượt xem) ghi cùng một key theo versionId, lượt thua thấy 0 dòng và không đụng gì.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.previewKey = :previewKey
             WHERE v.id = :id
               AND v.previewKey IS NULL
               AND v.previewFailedAt IS NULL
            """)
    int casPreviewReady(@Param("id") String id, @Param("previewKey") String previewKey);

    /** AF C2 — kết luận VĨNH VIỄN không sinh được preview; cùng điều kiện loại trừ với {@link #casPreviewReady}. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.previewFailedAt = :failedAt
             WHERE v.id = :id
               AND v.previewKey IS NULL
               AND v.previewFailedAt IS NULL
            """)
    int casPreviewFailed(@Param("id") String id, @Param("failedAt") LocalDateTime failedAt);

    /**
     * AF C4 — ứng viên của {@code ReviewPreviewJanitor}: ảnh READY còn sống chưa có kết luận preview, READY trước
     * {@code readyBefore} (hoặc không có mốc — dữ liệu import). Cũ nhất trước. Dùng index V25 {@code ReviewVersion_previewPending_idx}.
     */
    @CrossWorkspaceQuery("AF C4 — sweep preview toàn hệ thống, không thuộc workspace nào")
    @Query("""
            SELECT v.id FROM ReviewVersion v
             WHERE v.mediaKind = :image
               AND v.pipelineStatus = :ready
               AND v.previewKey IS NULL
               AND v.previewFailedAt IS NULL
               AND v.deletedAt IS NULL
               AND (v.readyAt IS NULL OR v.readyAt < :readyBefore)
             ORDER BY v.readyAt ASC NULLS FIRST, v.id ASC
            """)
    List<String> findPreviewCandidateIds(@Param("image") xyz.hustlytasker.review.entity.ReviewMediaKind image,
                                         @Param("ready") ReviewPipelineStatus ready,
                                         @Param("readyBefore") LocalDateTime readyBefore,
                                         Limit limit);

    /** H1 — như {@link #countByR2KeyAndIdNot}, cho Mux: bản copy chung {@code muxPlaybackId}, {@code muxAssetId} null. */
    @CrossWorkspaceQuery("H1 — đếm tham chiếu media: không suy chủ sở hữu object từ key hay workspace")
    long countByMuxPlaybackIdAndIdNot(String muxPlaybackId, String id);

    /** H1 — người nhận {@code muxAssetId} khi hàng đang giữ nó bị purge: hàng cũ nhất cùng playback chưa giữ id nào. */
    @CrossWorkspaceQuery("H1 — đếm tham chiếu media: không suy chủ sở hữu object từ key hay workspace")
    Optional<ReviewVersion> findFirstByMuxPlaybackIdAndMuxAssetIdIsNullOrderByCreatedAtAscIdAsc(String muxPlaybackId);

    /**
     * H1 — chuyển {@code muxAssetId} sang hàng còn sống. Webhook Mux khớp version theo cột này
     * ({@link #findByMuxAssetId}), và nó UNIQUE (V1:3189) ⇒ caller phải xoá + flush hàng cũ TRƯỚC.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ReviewVersion v SET v.muxAssetId = :muxAssetId WHERE v.id = :id AND v.muxAssetId IS NULL")
    int handOverMuxAsset(@Param("id") String id, @Param("muxAssetId") String muxAssetId);

    /** H1 — dry-run: trong các ứng viên, bao nhiêu hàng còn hàng khác cùng {@code r2Key} (object sẽ được giữ lại). */
    @CrossWorkspaceQuery("Cron purge quét toàn hệ thống — không có workspace nào để scope theo")
    @Query("SELECT count(v) FROM ReviewVersion v WHERE v.id IN :ids AND v.r2Key IS NOT NULL " +
            "AND EXISTS (SELECT 1 FROM ReviewVersion o WHERE o.r2Key = v.r2Key AND o.id <> v.id)")
    long countSharingR2KeyAmong(@Param("ids") Collection<String> ids);

    /** H1 — dry-run: như {@link #countSharingR2KeyAmong}, theo {@code muxPlaybackId}. */
    @CrossWorkspaceQuery("Cron purge quét toàn hệ thống — không có workspace nào để scope theo")
    @Query("SELECT count(v) FROM ReviewVersion v WHERE v.id IN :ids AND v.muxPlaybackId IS NOT NULL " +
            "AND EXISTS (SELECT 1 FROM ReviewVersion o WHERE o.muxPlaybackId = v.muxPlaybackId AND o.id <> v.id)")
    long countSharingMuxPlaybackAmong(@Param("ids") Collection<String> ids);

    // ── P6 Giai đoạn E · deleteItems ──────────────────────────────────────────────────────────────

    /**
     * E1 — mọi version CÒN SỐNG của một mẻ asset đang bị xoá.
     *
     * <p>Version không bao giờ là thứ người dùng chọn trong {@code items[]} (xem
     * {@code ReviewTrashItemType}), nhưng nó VẪN phải được đóng dấu: cả ba nhãn cạnh
     * "{@code deletedAt + deleteBatchId}" của class diagram, và — quan trọng hơn — sweep của F16 quét
     * THEO VERSION (D9.3), nên một version không mang {@code deletedAt} sẽ không bao giờ được dọn kể cả
     * khi {@code OPEN_ITEMS} H16 được bật.
     */
    List<ReviewVersion> findByWorkspaceIdAndAssetIdInAndDeletedAtIsNull(
            String workspaceId, Collection<String> assetIds);

    /** E1 — đóng dấu thùng rác cho một mẻ version. Cùng hợp đồng hai bảng kia, kể cả điều kiện
     * {@code workspaceId} mà {@code WorkspaceScopedRepositoryTest} đòi. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.deletedAt = :now, v.deletedById = :userId, v.deleteBatchId = :batchId
             WHERE v.id IN :ids AND v.deletedAt IS NULL
               AND v.workspaceId = :workspaceId
            """)
    int softDeleteBatch(@Param("workspaceId") String workspaceId,
                        @Param("ids") Collection<String> ids,
                        @Param("now") LocalDateTime now,
                        @Param("userId") String userId,
                        @Param("batchId") String batchId);

    // ── P6 Giai đoạn F · restoreItems ─────────────────────────────────────────────────────────────

    /**
     * F1 — mọi hàng version đang trong thùng rác thuộc các mẻ đã cho.
     *
     * <p>Đây là câu biến "người dùng chọn vài mục" thành "khôi phục cả mẻ" (msg#20). Lọc
     * {@code workspaceId} ngay trong query, cùng lý do mọi câu khác của lane này.
     */
    List<ReviewVersion> findByWorkspaceIdAndDeleteBatchIdInAndDeletedAtIsNotNull(
            String workspaceId, Collection<String> deleteBatchIds);

    /**
     * F1 — hàng trong thùng rác KHÔNG có {@code deleteBatchId}.
     *
     * <p>⚠️ Không phải phòng xa: {@code deleteBatchId} nullable từ baseline, và dữ liệu do hệ Next.js cũ
     * để lại có thể không mang nó. Khôi phục "theo mẻ" với mẻ {@code null} sẽ kéo TOÀN BỘ hàng null của
     * workspace — nên những hàng đó phải đi đường riêng, theo đúng id người dùng chọn.
     */
    List<ReviewVersion> findByWorkspaceIdAndIdInAndDeletedAtIsNotNull(
            String workspaceId, Collection<String> ids);

    /**
     * F1 — gỡ dấu thùng rác cho một mẻ version. Đối xứng {@link #softDeleteBatch}.
     *
     * <p>Xoá sạch cả ba cột chứ không chỉ {@code deletedAt}: giữ lại {@code deleteBatchId} của một hàng
     * đã sống lại nghĩa là lượt xoá SAU nó (mẻ khác) sẽ không phân biệt được, và lượt khôi phục kế tiếp
     * kéo nhầm. {@code deletedById} cũng vậy — nó trả lời "ai bỏ vào thùng rác", câu hỏi không còn nghĩa
     * khi hàng đã ra khỏi đó.
     *
     * <p>⚠️ {@code orphanedFromPurge} <b>KHÔNG</b> bị xoá ở đây: nó ghi lại rằng mục này đã từng mất chỗ
     * cũ, và đó là sự thật vẫn đúng sau khi khôi phục — F16 D9.1 đặt cột này ra chính vì "ai đó phải biết
     * ở đâu". Đường ghi nó là {@link #reHomeToRoot}.
     *
     * <p>{@code deletedAt IS NOT NULL} trong WHERE: cùng khuôn phòng-đua của {@link #softDeleteBatch},
     * lần này theo chiều ngược. Hai request khôi phục chồng nhau thì chỉ một cái đếm được.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.deletedAt = null, v.deletedById = null, v.deleteBatchId = null
             WHERE v.id IN :ids AND v.deletedAt IS NOT NULL
               AND v.workspaceId = :workspaceId
            """)
    int restoreBatch(@Param("workspaceId") String workspaceId, @Param("ids") Collection<String> ids);

    // ── RV Giai đoạn G · File Explorer ────────────────────────────────────────────────────────────

    /**
     * G4/G7/G8 — thống kê version SỐNG theo asset trong một câu: {@code [assetId, số version, tổng commentCount, tổng
     * sizeBytes]}. Danh sách con dùng hai cột giữa; di chuyển/group/ungroup dùng cột cuối để chuyển {@code totalSizeBytes}
     * giữa hai thư mục theo đúng nghĩa F06 (mọi version đều chiếm chỗ).
     */
    /**
     * QA S3B-003 — the task has a live output holding a live version in one of {@code statuses} (an upload that finished):
     * what its editor hands in. Deleted outputs and versions (the bin) are nothing to review.
     */
    @Query("""
            SELECT count(v) > 0
              FROM ReviewVersion v
             WHERE v.workspaceId = :workspaceId AND v.deletedAt IS NULL AND v.pipelineStatus IN :statuses
               AND v.assetId IN (SELECT a.id FROM ReviewAsset a
                                  WHERE a.workspaceId = :workspaceId AND a.taskId = :taskId AND a.deletedAt IS NULL)
            """)
    boolean existsUploadedCutOfTask(@Param("workspaceId") String workspaceId, @Param("taskId") String taskId,
                                    @Param("statuses") Collection<ReviewPipelineStatus> statuses);

    @Query("""
            SELECT v.assetId, count(v), COALESCE(SUM(v.commentCount), 0), COALESCE(SUM(v.sizeBytes), 0)
              FROM ReviewVersion v
             WHERE v.workspaceId = :workspaceId AND v.assetId IN :assetIds AND v.deletedAt IS NULL
             GROUP BY v.assetId
            """)
    List<Object[]> liveStatsByAsset(@Param("workspaceId") String workspaceId, @Param("assetIds") Collection<String> assetIds);

    /**
     * F17 E (StorageUsagePort): byte file CÒN SỐNG trong các workspace — thùng rác không tính (legacy D5). Scalar, không phải multi-row.
     * <p>OC C1 (N51): version FAILED không tính — không có file dùng được, và trước đây nó chiếm hạn mức vĩnh viễn. UPLOADING vẫn
     * tính (= "đặt chỗ" của F17 E: initiate đã được duyệt theo số khai).
     */
    @Query("""
            SELECT COALESCE(SUM(v.sizeBytes), 0) FROM ReviewVersion v
             WHERE v.workspaceId IN :workspaceIds AND v.deletedAt IS NULL
               AND v.pipelineStatus <> :excluded
            """)
    long sumLiveBytesByWorkspaceIds(@Param("workspaceIds") Collection<String> workspaceIds,
                                    @Param("excluded") ReviewPipelineStatus excluded);

    /** Tham số thay literal enum — literal sinh cast sai kiểu PG (xem javadoc đầu interface). */
    default long sumLiveBytesByWorkspaceIds(Collection<String> workspaceIds) {
        return sumLiveBytesByWorkspaceIds(workspaceIds, ReviewPipelineStatus.FAILED);
    }

    // ── Velox Storage (VX-D24): the same live bytes, split by what the version is. Scalars.

    /** Current versions of live assets attached to a task — "Deliverables". */
    @Query("""
            SELECT COALESCE(SUM(v.sizeBytes), 0) FROM ReviewVersion v, ReviewAsset a
             WHERE v.assetId = a.id AND a.currentVersionId = v.id AND a.taskId IS NOT NULL
               AND v.workspaceId IN :workspaceIds AND v.deletedAt IS NULL AND a.deletedAt IS NULL
            """)
    long sumCurrentDeliverableBytes(@Param("workspaceIds") Collection<String> workspaceIds);

    /** Current versions of live assets on no task — "Raw sources" (footage, brand assets uploaded to Storage). */
    @Query("""
            SELECT COALESCE(SUM(v.sizeBytes), 0) FROM ReviewVersion v, ReviewAsset a
             WHERE v.assetId = a.id AND a.currentVersionId = v.id AND a.taskId IS NULL
               AND v.workspaceId IN :workspaceIds AND v.deletedAt IS NULL AND a.deletedAt IS NULL
            """)
    long sumCurrentRawBytes(@Param("workspaceIds") Collection<String> workspaceIds);

    /** Live versions that are no longer an asset's current one — "Old versions", the first thing worth cleaning. */
    @Query("""
            SELECT COALESCE(SUM(v.sizeBytes), 0) FROM ReviewVersion v, ReviewAsset a
             WHERE v.assetId = a.id AND (a.currentVersionId IS NULL OR a.currentVersionId <> v.id)
               AND v.workspaceId IN :workspaceIds AND v.deletedAt IS NULL AND a.deletedAt IS NULL
            """)
    long sumOldVersionBytes(@Param("workspaceIds") Collection<String> workspaceIds);

    /**
     * "Where your storage goes" — live bytes and live files per client: the asset's own (a project's raw files), else its
     * task's (a deliverable); null = on neither. Rows of {@code [clientId, bytes, files]}; the service rolls projects up
     * into their brand.
     */
    @Query("""
            SELECT COALESCE(a.clientId, CAST(t.clientId AS String)), COALESCE(SUM(v.sizeBytes), 0), COUNT(DISTINCT a.id)
              FROM ReviewVersion v JOIN ReviewAsset a ON v.assetId = a.id LEFT JOIN Task t ON t.id = a.taskId
             WHERE v.workspaceId IN :workspaceIds AND v.deletedAt IS NULL AND a.deletedAt IS NULL
               AND v.pipelineStatus <> :excluded
             GROUP BY COALESCE(a.clientId, CAST(t.clientId AS String))
            """)
    List<Object[]> liveBytesByClientInWorkspaceIds(@Param("workspaceIds") Collection<String> workspaceIds,
                                     @Param("excluded") ReviewPipelineStatus excluded);

    default List<Object[]> liveBytesByClientInWorkspaceIds(Collection<String> workspaceIds) {
        return liveBytesByClientInWorkspaceIds(workspaceIds, ReviewPipelineStatus.FAILED);
    }

    /** Versions in the trash (soft-deleted, not yet purged) — not counted against the plan, but still stored. */
    @Query("SELECT COALESCE(SUM(v.sizeBytes), 0) FROM ReviewVersion v WHERE v.workspaceId IN :workspaceIds AND v.deletedAt IS NOT NULL")
    long sumTrashBytesByWorkspaceIds(@Param("workspaceIds") Collection<String> workspaceIds);

    /**
     * AF A1.3 (D-AF-2) — trỏ {@code r2Key} sang key cuối sau khi complete copy object khỏi key staging. Câu UPDATE riêng
     * thay vì {@code save(version)}: entity đã bị {@code clearAutomatically} của {@code casClaimUploaded} tách khỏi
     * persistence context, {@code save} lúc này là merge cả bản cũ — kéo {@code pipelineStatus} về UPLOADING.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ReviewVersion v SET v.r2Key = :r2Key WHERE v.id = :id")
    int updateR2Key(@Param("id") String id, @Param("r2Key") String r2Key);

    // ── RV Giai đoạn H4 · version trong thùng rác + luật head ─────────────────────────────────────────

    /**
     * H4 deleteItems — {@code [id, assetId]} của các version được chọn, lọc workspace. Projection chứ không entity: entity nạp
     * TRƯỚC khoá hàng asset nằm lại persistence context, và câu đọc sau khoá trả lại đúng bản cũ đó ({@code pipelineStatus}
     * trước khi upload kịp đổi) — kiểm {@code 1330} sẽ đọc sai.
     */
    @Query("SELECT v.id, v.assetId FROM ReviewVersion v WHERE v.workspaceId = :workspaceId AND v.id IN :ids")
    List<Object[]> findAssetIdsByWorkspaceIdAndIdIn(@Param("workspaceId") String workspaceId,
                                                    @Param("ids") Collection<String> ids);

    /**
     * H5 gộp — MỌI version của asset, kể cả trong thùng rác, số tăng dần. Gộp phải dời hết: {@code ReviewVersion_assetId_fkey}
     * là CASCADE, sót một hàng là nó bị xoá cùng asset nguồn.
     */
    List<ReviewVersion> findByWorkspaceIdAndAssetIdOrderByVersionNumberAsc(String workspaceId, String assetId);

    /** H5 — dời một version sang asset khác với số mới (tách giữ số, gộp đánh số tiếp sau số lớn nhất của đích). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ReviewVersion v SET v.assetId = :assetId, v.versionNumber = :versionNumber WHERE v.id = :id")
    int moveToAsset(@Param("id") String id, @Param("assetId") String assetId, @Param("versionNumber") int versionNumber);

    /** H4 restoreItems — version được chọn (sống hoặc trong thùng rác), lọc workspace. */
    List<ReviewVersion> findByWorkspaceIdAndIdIn(String workspaceId, Collection<String> ids);

    /** H quy ước 2 — ứng viên head: version SỐNG, READY, số lớn nhất. */
    Optional<ReviewVersion> findFirstByWorkspaceIdAndAssetIdAndPipelineStatusAndDeletedAtIsNullOrderByVersionNumberDesc(
            String workspaceId, String assetId, ReviewPipelineStatus pipelineStatus);

    /** H quy ước 2 — số của head cũ (bất biến sau khi tạo, nên đọc scalar là đủ). */
    @Query("SELECT v.versionNumber FROM ReviewVersion v WHERE v.id = :id")
    Integer findVersionNumber(@Param("id") String id);

    /**
     * H4 listTrash — trang đầu phía version: chỉ version xoá LẺ, tức asset của nó còn sống. Version nằm trong asset đã xoá đi
     * theo mục ASSET (khôi phục asset là khôi phục chúng). Khuôn {@code ReviewAssetRepository.findTrashFirstPage}.
     */
    @Query("""
            SELECT v FROM ReviewVersion v
            WHERE v.workspaceId = :workspaceId AND v.deletedAt IS NOT NULL
              AND EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.id = v.assetId AND a.deletedAt IS NULL)
            ORDER BY v.deletedAt DESC, v.id DESC
            """)
    List<ReviewVersion> findTrashFirstPage(@Param("workspaceId") String workspaceId, Limit limit);

    /** H4 listTrash — trang sau, keyset theo con trỏ chung của ba nguồn. */
    @Query("""
            SELECT v FROM ReviewVersion v
            WHERE v.workspaceId = :workspaceId AND v.deletedAt IS NOT NULL
              AND EXISTS (SELECT 1 FROM ReviewAsset a WHERE a.id = v.assetId AND a.deletedAt IS NULL)
              AND (v.deletedAt < :cursorDeletedAt
                   OR (v.deletedAt = :cursorDeletedAt AND v.id < :cursorId))
            ORDER BY v.deletedAt DESC, v.id DESC
            """)
    List<ReviewVersion> findTrashAfter(@Param("workspaceId") String workspaceId,
                                       @Param("cursorDeletedAt") LocalDateTime cursorDeletedAt,
                                       @Param("cursorId") String cursorId,
                                       Limit limit);
}
