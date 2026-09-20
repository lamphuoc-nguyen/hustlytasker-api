package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.CopyReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderBatchRequest;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.EnsureProjectFolderRequest;
import xyz.hustlytasker.review.dto.request.GroupReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.MoveReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewAssetRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.StackReviewAssetsRequest;
import xyz.hustlytasker.review.dto.response.ReviewAssetVersionsResponse;
import xyz.hustlytasker.review.dto.response.ReviewExplorerAssetResponse;
import xyz.hustlytasker.review.dto.response.SignedUrlResponse;
import xyz.hustlytasker.review.dto.response.ReviewExplorerMutationResponses;
import xyz.hustlytasker.review.dto.response.ReviewFolderChildrenResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderDetailResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderManifestResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderResponse;
import xyz.hustlytasker.review.dto.response.ReviewTreeResponse;

/**
 * RV Giai đoạn G — File Explorer I: cây thư mục review cho nhân viên. Không diagram nào vẽ phần này; hợp đồng theo khuôn Java có
 * sẵn của module (xem đầu mục G của {@code RV_REVIEW_COMPLETION_CHECKLIST.md}).
 *
 * <p><b>Quyền:</b> mọi thành viên workspace đọc và ghi toàn cây ({@code Q-RV-5} — không phạm vi thư mục cho editor); riêng
 * ungroup là của người tạo thư mục hoặc ADMIN/OWNER. Đường đọc chỉ cần tư cách thành viên; đường ghi đòi workspace ACTIVE và
 * khoá ghi theo gói.
 *
 * <p><b>Va tên ({@code Q-RV-13}):</b> tạo mới (thư mục, group) tự thêm " (n)"; đổi tên, di chuyển, ungroup va tên thì 409
 * {@code 1316} và không ghi gì.
 */
public interface ReviewExplorerService {

    ReviewTreeResponse getTree(String callerUserId, String workspaceId);

    ReviewFolderResponse createFolder(String callerUserId, CreateReviewFolderRequest request);

    /**
     * Velox — the project's own folder (raw files & assets): found by {@code clientId}, created under the root on first
     * use. Uploading into it never creates tasks. Same access as {@link #createFolder} (MEMBER, plan write lock).
     */
    ReviewFolderResponse ensureProjectFolder(String callerUserId, EnsureProjectFolderRequest request);

    ReviewFolderDetailResponse getFolder(String callerUserId, String folderId);

    ReviewFolderResponse renameFolder(String callerUserId, String folderId, RenameReviewFolderRequest request);

    /** {@code folderId = "root"} + {@code workspaceId} = gốc của workspace (client không cầm id gốc khi mở màn hình). */
    ReviewFolderChildrenResponse getChildren(String callerUserId, String folderId, String workspaceId,
                                             String sort, String dir, String cursor, int limit);

    ReviewExplorerMutationResponses.Move moveItems(String callerUserId, MoveReviewItemsRequest request);

    ReviewExplorerMutationResponses.Group groupItems(String callerUserId, GroupReviewItemsRequest request);

    ReviewExplorerMutationResponses.Ungroup ungroupFolder(String callerUserId, String folderId);

    /**
     * RV H2 — dựng cây thư mục khi kéo thả cả thư mục. Khác {@link #createFolder} có chủ ý: thư mục con sống cùng tên (không
     * phân biệt hoa thường) được DÙNG LẠI chứ không tự " (n)" — thả lại cùng thư mục thì file trùng tên thành version mới
     * (luật F06). Một transaction dưới khoá cây.
     */
    ReviewExplorerMutationResponses.FolderBatch createFolderBatch(String callerUserId, CreateReviewFolderBatchRequest request);

    /**
     * RV H3 ({@code Q-RV-22}) — chỉ đổi tên; không {@code reset-name}, không tự đồng bộ tên theo task. Va tên asset sống cùng thư
     * mục ⇒ 409 {@code 1316} (không tự " (n)"). ⚠️ Luật F06 "trùng tên = version mới" đi theo TÊN: đổi tên thì các lần upload
     * sau mang tên cũ sẽ tạo asset mới, mang tên mới sẽ thành version của asset này — đúng ý.
     */
    ReviewExplorerAssetResponse renameAsset(String callerUserId, String assetId, RenameReviewAssetRequest request);

    /** RV H3 — asset + mọi version sống, số lớn trước, đánh dấu head. */
    ReviewAssetVersionsResponse listAssetVersions(String callerUserId, String assetId);

    /** RV H3 — URL GET ký 900s tới bản gốc của MỘT version READY, kèm tên tải về tiếng Việt nguyên vẹn. */
    SignedUrlResponse issueVersionDownloadUrl(String callerUserId, String versionId);

    /**
     * RV H5 — tách một version sống thành asset mới cùng thư mục: tên = {@code fileName} (trùng ⇒ " (n)" trước đuôi), giữ
     * {@code versionNumber}, head = version nếu READY; comment đi theo version (FK), link chia sẻ / đăng ký của khách ở lại
     * asset cũ. Tách head ⇒ head asset cũ lùi theo luật chung, không bridge.
     */
    ReviewExplorerMutationResponses.Detach detachVersion(String callerUserId, String versionId);

    /**
     * RV H5 — gộp nguồn vào đích thành một chồng version: dời MỌI version của nguồn (kể cả trong thùng rác) đánh số tiếp, dời
     * đăng ký của khách, xoá cứng nguồn. Head đích tiến lên ⇒ bridge {@code Q-RV-20}.
     */
    ReviewExplorerMutationResponses.Stack stackAssets(String callerUserId, String targetAssetId, StackReviewAssetsRequest request);

    /**
     * RV H6 ({@code Q-RV-14}, {@code Q-RV-21}) — copy thư mục/asset vào thư mục đích, DÙNG CHUNG media: bản copy trỏ cùng
     * {@code r2Key}/{@code thumbnailKey}/{@code previewKey} (AF C2)/{@code muxPlaybackId} với head READY của nguồn, {@code muxAssetId} null (UNIQUE). Không
     * byte nào nhân bản; hạn mức vẫn tính theo từng hàng version. Purge đếm tham chiếu từ H1 nên xoá bản gốc không làm hỏng bản
     * copy. Không gắn task, không phát {@code ReviewVersionReadyEvent}, không chép comment/share. Một transaction.
     */
    ReviewExplorerMutationResponses.Copy copyItems(String callerUserId, CopyReviewItemsRequest request);

    /**
     * RV H7 ({@code Q-RV-17}) — manifest tải cả thư mục: URL ký 900s cho head READY của mọi asset sống trong cây con sống, tối đa
     * 1000 tệp (vượt ⇒ {@code 1335}, không cắt), 12 lượt / 10 phút theo người gọi + workspace. {@code folderId = "root"} +
     * {@code workspaceId} = gốc.
     */
    ReviewFolderManifestResponse getFolderManifest(String callerUserId, String folderId, String workspaceId);
}
