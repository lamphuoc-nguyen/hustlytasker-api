package xyz.hustlytasker.review.service;

/**
 * F16 D9 — {@code PurgeLib.purgeExpiredTrash(batchSize) : 30 ngày} của class diagram, sweep <b>(e)</b>
 * của {@code ReviewJanitorFn}.
 *
 * <h2>⚠️ Đây là thứ phá huỷ nhất của F16, và nó chạy DRY-RUN vĩnh viễn</h2>
 * Một lượt purge thật động vào <b>ba hệ thống</b> — hàng dữ liệu, asset trên Mux, object trên R2 — và
 * hai cái sau <b>không nằm trong tầm rollback của transaction nào</b>. Phần DB thì cascade sang
 * {@code ReviewComment} — <b>bảng mà class diagram của F16 không vẽ ở đâu cả</b>, và nó chứa lịch sử bình
 * luận của KHÁCH HÀNG. ({@code ShareLinkItem}/{@code GuestSubscription} treo vào asset, không vào version —
 * asset ở lại nên chúng không bị cuốn theo; bản javadoc trước ghi nhầm, sửa ở RV H1.)
 *
 * <p>Vì thế D9.4: <b>build đủ hình dạng, xoá con số không</b>.
 * {@code ReviewTrashPurgeJanitor} truyền cứng {@link PurgeMode#DRY_RUN} và không có biến môi trường
 * nào đổi được điều đó. Bật xoá thật là một quyết định riêng, có trigger riêng
 * ({@code OPEN_ITEMS.md} <b>H16</b>) — cùng kỷ luật shadow-mode mà F13 D8 ({@code MonthlyRank.rank})
 * và H5 ({@code Task.profileId}) đã dùng. Cố ý <b>không</b> làm nó thành một cờ cấu hình: một cờ là
 * thứ ai đó lật trong lúc đang làm việc khác, còn cái này phải đi qua review code.
 *
 * <h2>Quét theo VERSION, không theo asset (D9.3)</h2>
 * Bằng chứng quyết định: {@code orphanedFromPurge} là cột của {@code ReviewAsset}/{@code ReviewFolder}
 * chứ <b>không</b> phải của {@code ReviewVersion} — hai cột đó chỉ có nghĩa nếu thứ bị purge là con của
 * chúng còn bản thân chúng ở lại. Hệ Next.js cũ purge theo version, và D9.2/D9.3 chọn đi đúng workflow
 * đó thay vì thiết kế lại.
 *
 * <h2>Những việc sweep này làm mà hệ cũ KHÔNG làm</h2>
 * <ol>
 *   <li><b>Chặn xoá bản đang là head.</b> {@code ReviewAsset_currentVersionId_fkey} là
 *       {@code ON DELETE SET NULL}: không có guard thì lệnh xoá <b>thành công</b> và âm thầm để
 *       {@code currentVersionId = NULL}. Vá, vì nó tốn đúng một vị ngữ — và RV H1 kiểm lại vị ngữ đó dưới khoá
 *       hàng ngay trước khi xoá.</li>
 *   <li><b>Đếm số {@code ReviewComment} sẽ bị huỷ.</b> Mất mát này được D9.2 <b>chấp nhận</b>, không
 *       phải bỏ qua — nên nó phải là một con số trong log mỗi lượt, không phải một điều bất ngờ.</li>
 *   <li><b>Đếm asset/folder đã soft-delete quá hạn mà purge-theo-version không bao giờ đọc tới.</b>
 *       Đó là lỗ hổng của thiết kế cũ ({@code OPEN_ITEMS.md} <b>H18</b>); F16 <b>đo</b> nó thay vì
 *       <b>vá</b> nó, vì vá là build một sweep cấp asset mà không diagram nào vẽ. Đếm thì miễn phí, và
 *       nó cũng chính là thứ khép lại <b>N14</b> mà không cần chuỗi kết nối Neon.</li>
 *   <li><b>RV H1 — đếm tham chiếu media.</b> Bản copy (RV H6) dùng chung {@code r2Key}/{@code muxPlaybackId} với
 *       nguồn; object R2 / Mux asset chỉ bị xoá khi không còn hàng version nào trỏ tới (hệ cũ xoá thẳng —
 *       {@code RV-10}).</li>
 * </ol>
 */
public interface ReviewTrashPurgeService {

    /**
     * Chạy một lượt purge.
     *
     * <p>Idempotent ở cả hai chế độ (F16 D2 — đó là lý do sweep này không cần lock): {@code DRY_RUN}
     * không ghi gì cả, còn {@code EXECUTE} chạy lần hai chỉ tìm thấy tập rỗng vì lần đầu đã xoá.
     */
    PurgeReport purgeExpiredTrash(PurgeMode mode);

    /**
     * Chế độ chạy. <b>Không phải cấu hình</b> — tham số của method, để nơi gọi phải nói ra ý định của
     * mình ngay tại chỗ gọi và người đọc thấy được nó mà không phải đi tra một file yml.
     */
    enum PurgeMode {
        /** Đếm và log "sẽ xoá gì", KHÔNG chạm vào DB / Mux / R2. Chế độ DUY NHẤT scheduler dùng. */
        DRY_RUN,
        /**
         * Xoá thật, cả ba hệ thống. <b>Chưa có đường chạy nào trong production gọi tới đây</b> — xem
         * javadoc class và {@code OPEN_ITEMS.md} H16. Test của D9.2 gọi thẳng chế độ này để ghim
         * blast radius của cascade; đó là caller duy nhất hiện nay, và đúng như D9.2 yêu cầu.
         */
        EXECUTE
    }

    /**
     * Kết quả một lượt. Ở {@link PurgeMode#DRY_RUN}, {@link #deleted()}, {@link #externalCleanupFailures()} và
     * {@link #skippedRaced()} luôn bằng 0 — đó là bất biến mà test của D9.4 ghim.
     *
     * @param candidates                 số version qua được cửa sổ hạn VÀ qua được head-guard
     * @param commentsAtRisk             số {@code ReviewComment} sẽ bị cascade huỷ theo (D9.2)
     * @param heldByHeadGuard            số version quá hạn nhưng bị giữ lại vì vẫn là head của asset
     * @param softDeletedAssetsPastWindow  asset soft-delete quá hạn mà KHÔNG sweep nào dọn (H18)
     * @param softDeletedFoldersPastWindow folder soft-delete quá hạn mà KHÔNG sweep nào dọn (H18)
     * @param deleted                    số version thật sự bị xoá (0 ở dry-run)
     * @param externalCleanupFailures    số lần dọn Mux/R2 sau commit thất bại ⇒ media mồ côi, cha đã
     *                                   được đánh {@code orphanedFromPurge} (0 ở dry-run)
     * @param sharedR2Kept               RV H1 — version (đã xoá, hoặc ứng viên ở dry-run) mà object R2 còn hàng khác
     *                                   dùng chung ⇒ object được giữ lại
     * @param sharedMuxKept              RV H1 — như trên, cho Mux asset theo {@code muxPlaybackId}
     * @param skippedRaced               RV H1 — ứng viên bị bỏ qua vì kiểm lại dưới khoá thấy nó đã biến mất, được
     *                                   khôi phục hoặc vừa thành head (0 ở dry-run)
     */
    record PurgeReport(int candidates,
                       long commentsAtRisk,
                       long heldByHeadGuard,
                       long softDeletedAssetsPastWindow,
                       long softDeletedFoldersPastWindow,
                       int deleted,
                       int externalCleanupFailures,
                       long sharedR2Kept,
                       long sharedMuxKept,
                       int skippedRaced,
                       /** BG4 — số ứng viên theo từng cửa sổ (ngày → số hàng); cửa sổ mặc định luôn có mặt, kể cả 0. */
                       java.util.Map<Integer, Integer> candidatesByWindowDays) {
    }
}
