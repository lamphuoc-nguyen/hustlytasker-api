package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.CreateReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.GroupReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.MoveReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewFolderRequest;
import xyz.hustlytasker.review.dto.response.ReviewExplorerMutationResponses;
import xyz.hustlytasker.review.dto.response.ReviewFolderChildrenResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderDetailResponse;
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

    ReviewFolderDetailResponse getFolder(String callerUserId, String folderId);

    ReviewFolderResponse renameFolder(String callerUserId, String folderId, RenameReviewFolderRequest request);

    /** {@code folderId = "root"} + {@code workspaceId} = gốc của workspace (client không cầm id gốc khi mở màn hình). */
    ReviewFolderChildrenResponse getChildren(String callerUserId, String folderId, String workspaceId,
                                             String sort, String dir, String cursor, int limit);

    ReviewExplorerMutationResponses.Move moveItems(String callerUserId, MoveReviewItemsRequest request);

    ReviewExplorerMutationResponses.Group groupItems(String callerUserId, GroupReviewItemsRequest request);

    ReviewExplorerMutationResponses.Ungroup ungroupFolder(String callerUserId, String folderId);
}
