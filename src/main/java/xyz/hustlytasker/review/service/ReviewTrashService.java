package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.DeleteReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RestoreReviewItemsRequest;
import xyz.hustlytasker.review.dto.response.DeleteReviewItemsResponse;
import xyz.hustlytasker.review.dto.response.RestoreReviewItemsResponse;
import xyz.hustlytasker.review.dto.response.ReviewTrashListResponse;

/**
 * P6 Giai đoạn E — thùng rác của lane Review. Ánh xạ {@code ReviewFoldersLib} của class diagram
 * ({@code deleteItems(items)} · {@code listTrash(workspaceId, cursor)} · {@code restoreItems(items)}),
 * cả ba đều đã build (E: hai method đầu · F: {@code restoreItems}).
 *
 * <h2>Vì sao lane này tồn tại</h2>
 * {@code P6-3}: {@code ReviewTrashPurgeJanitor} đã quét một thùng rác mà <b>không đường Java nào bỏ đồ
 * vào được</b> — {@code grep setDeletedAt} trên {@code review/*} trả về 0 trước lượt này. Sweep đó vì thế
 * chỉ có thể tìm thấy hàng do hệ Next.js cũ tạo. Giai đoạn E là đường VÀO còn thiếu.
 *
 * <h2>⚠️ Điều lane này KHÔNG làm, và người dùng phải được cho biết</h2>
 * {@code Q-P6-3} = (b) chốt <b>không</b> build nút "Xoá vĩnh viễn" (Giai đoạn G bị loại), còn
 * {@code OPEN_ITEMS} <b>H16</b> giữ cron purge ở {@code DRY_RUN}. Nghĩa là sau P6, một item bị
 * {@code deleteItems} sẽ nằm trong thùng rác <b>cho tới khi H16 được bật</b> — "30 ngày rồi mất" mà state
 * diagram vẽ <b>chưa đúng</b> với repo này. Cùng hình dạng {@code P6-14} của lane Profile.
 */
public interface ReviewTrashService {

    /**
     * E1 — bỏ một mẻ folder/asset vào thùng rác, <b>quét cả subtree</b>, tất cả mang <b>cùng một</b>
     * {@code deleteBatchId} (state diagram: <i>"deleteItems - quét cả subtree cùng deleteBatchId"</i>).
     *
     * <p>Subtree của một FOLDER = mọi folder hậu duệ (BFS theo {@code parentId}) + mọi asset trong chúng
     * + mọi version của các asset đó. Subtree của một ASSET = chính nó + version của nó.
     *
     * <p><b>Idempotent theo từng hàng, không theo cả lượt.</b> Hàng đã nằm trong thùng rác được BỎ QUA,
     * không đóng dấu lại — nên {@code deleteBatchId} và {@code deletedAt} của mẻ trước còn nguyên và mẻ
     * đó vẫn khôi phục lại được đúng như cũ. Đây là nghĩa của self-loop <i>"deleteItems lại"</i> trên
     * state diagram. Chọn một mục đã ở trong thùng rác không phải lỗi; nó chỉ không được đếm.
     *
     * <p><b>Guard:</b> {@code requireReviewAccess(workspaceId)} = thành viên workspace (MEMBER trở lên) và
     * workspace phải còn {@code ACTIVE} — đây là đường GHI, xem javadoc {@code ReviewAccessGuard
     * .requireActiveWorkspace}. Mục thuộc workspace khác trả ĐÚNG lỗi mà một id bịa nhận được.
     */
    DeleteReviewItemsResponse deleteItems(String userId, DeleteReviewItemsRequest request);

    /**
     * E3 — danh sách thùng rác của một workspace, phân trang <b>keyset</b> (không offset).
     *
     * <p>Trả về folder và asset trộn chung, sắp theo {@code (deletedAt DESC, id DESC)}. Version không
     * xuất hiện: nó không phải thứ người dùng chọn được (xem {@code ReviewTrashItemType}).
     *
     * <p><b>Đây là đường ĐỌC</b>, nên workspace trong thùng rác vẫn liệt kê được — cùng ranh giới mà
     * {@code ReviewAccessGuard} đã vạch cho F08 F6: chặn đường đọc chỉ làm người dùng mất khả năng xem lại
     * thứ họ sắp khôi phục mà không ngăn được thiệt hại nào.
     */
    ReviewTrashListResponse listTrash(String userId, String workspaceId, String cursor, int limit);

    /**
     * F1 — khôi phục <b>theo {@code deleteBatchId}</b>, không theo id lẻ (msg#20 nguyên văn:
     * <i>"tx clear deletedAt theo deleteBatchId + re-home về root nếu parent đã mất"</i>). Một
     * transaction cho cả lượt.
     *
     * <p>Chọn một mục ⇒ khôi phục cả mẻ nó thuộc về. Đây là <b>hành vi người dùng</b> và nó đến từ
     * diagram: một lượt xoá là một đơn vị hoàn tác.
     *
     * <p><b>Re-home (F2):</b> mục nào có cha không dùng được sau lượt này thì về thư mục gốc của
     * workspace và bị đánh {@code orphanedFromPurge = true}. Với {@code ReviewFolder} thì
     * {@code path}/{@code depth} được viết lại — cho chính nó <b>và cho mọi hậu duệ trong mẻ</b> (F4);
     * không làm thế thì {@code path} chỉ vào một cây không còn tồn tại. {@code ReviewVersion} không có
     * đường re-home nào: nó không mang {@code orphanedFromPurge} ({@code P6-8}) và luôn theo asset.
     *
     * <p><b>Idempotent:</b> mục đã sống được bỏ qua, không tính vào {@code restored[]}.
     *
     * <p>⚠️ <b>Va tên là hỏng CẢ LƯỢT, không khôi phục một phần.</b> Hai partial unique index của review
     * loại hàng đã xoá mềm ra, nên tên của một mục trong thùng rác tái dùng được, và lượt khôi phục đẩy
     * nó trở lại tập còn sống. Ném {@code REVIEW_TRASH_RESTORE_NAME_CONFLICT} (1230) — cùng tiền lệ
     * {@code restoreWorkspace} (F02-1). Phương án "khôi phục một phần + {@code skipped[]}" (khuôn
     * {@code P6-11}/B2c của lane Client) là quyết định sản phẩm, chưa hỏi: {@code P6-21}.
     */
    RestoreReviewItemsResponse restoreItems(String userId, RestoreReviewItemsRequest request);
}
