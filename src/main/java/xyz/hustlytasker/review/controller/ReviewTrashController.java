package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.request.DeleteReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RestoreReviewItemsRequest;
import xyz.hustlytasker.review.dto.response.DeleteReviewItemsResponse;
import xyz.hustlytasker.review.dto.response.RestoreReviewItemsResponse;
import xyz.hustlytasker.review.dto.response.ReviewTrashListResponse;
import xyz.hustlytasker.review.service.ReviewTrashService;

/**
 * P6 Giai đoạn E — thùng rác review ({@code Q-P6-3} = (b)).
 *
 * <h2>⚠️ Đường {@code POST} này là của CHÚNG TA, không phải của diagram — và điều đó phải nói ra</h2>
 * Class diagram vẽ {@code ReviewTrashRoutes} với đúng <b>ba</b> route: {@code GET_trash()},
 * {@code POST_restore()}, {@code POST_purge()}. <b>Không có route nào cho {@code deleteItems}.</b> Trong
 * hệ Next.js cũ {@code deleteItems(items)} là một hàm của {@code ReviewFoldersLib} được gọi từ màn duyệt
 * thư mục, và nhãn cạnh nối {@code ReviewTrashRoutes → ReviewFoldersLib} ghi đúng
 * "{@code listTrash + restoreItems}" — không có {@code deleteItems}. Sequence diagram cũng không vẽ nó
 * một lần nào.
 *
 * <p>Nhưng {@code Q-P6-3} = (b) đã chốt <b>phải build đường VÀO</b> ({@code P6-3}: thùng rác không cách
 * nào bỏ đồ vào được), nên bề mặt HTTP là thứ phải tự chọn. Chọn {@code POST /api/v1/review/trash} vì nó
 * đọc đúng nghĩa "bỏ các mục này vào thùng rác" và nằm cạnh {@code POST .../trash/restore} mà diagram CÓ
 * vẽ. Ghi lại ở đây để người đối chiếu diagram sau này không đi tìm một route không tồn tại. Xem
 * {@code P6-15}.
 *
 * <p>Hai route còn lại thì <b>có</b> trên diagram: {@code GET_trash} và {@code POST_restore} —
 * {@code POST /api/v1/review/trash/restore} khớp msg#12 nguyên văn. Chỉ {@code POST_purge} là không
 * build ({@code Q-P6-3} = (b), Giai đoạn G bị loại).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Trash API", description = "P6 Giai đoạn E + F: bỏ folder/asset vào thùng rác, liệt kê, và khôi phục")
public class ReviewTrashController {

    private final ReviewTrashService reviewTrashService;

    @PostMapping("/api/v1/review/trash")
    @Operation(summary = "E1: Bỏ folder/asset vào thùng rác — quét cả subtree, mọi hàng mang cùng một "
            + "deleteBatchId. Idempotent theo từng hàng: mục đã ở trong thùng rác được bỏ qua, không "
            + "đóng dấu lại. Yêu cầu là thành viên workspace và workspace còn ACTIVE. RV H4: type VERSION xoá lẻ một version "
            + "(đang upload/nén ⇒ 1330; chọn hết version sống ⇒ xoá cả asset; xoá head ⇒ head về version READY số lớn nhất).")
    public ResponseEntity<ApiResponse<DeleteReviewItemsResponse>> deleteItems(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody DeleteReviewItemsRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewTrashService.deleteItems(userId, request)));
    }

    @PostMapping("/api/v1/review/trash/restore")
    @Operation(summary = "F1: Khôi phục từ thùng rác — chọn một mục sẽ khôi phục CẢ MẺ của nó "
            + "(theo deleteBatchId, msg#20). Mục nào có thư mục cha vẫn còn trong thùng rác thì được đưa "
            + "về thư mục gốc và liệt kê trong movedToRoot. Va tên ở vị trí cũ ⇒ hỏng cả lượt (1230). RV H4: VERSION mà asset "
            + "đang trong thùng rác ⇒ 1336; head tiến lên bản mới hơn ⇒ thu hồi link khách + task về A2 (Q-RV-20); counter "
            + "thư mục được cộng lại.")
    public ResponseEntity<ApiResponse<RestoreReviewItemsResponse>> restoreItems(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody RestoreReviewItemsRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewTrashService.restoreItems(userId, request)));
    }

    @GetMapping("/api/v1/review/trash")
    @Operation(summary = "E3: Thùng rác của một workspace — folder, asset và (RV H4) version xoá lẻ của asset còn sống "
            + "(kèm assetId, versionNumber) trộn chung, mới xoá trước, "
            + "phân trang keyset (cursor đục, KHÔNG phải offset). cursor rỗng = trang đầu; nextCursor "
            + "null trong response = hết trang.")
    public ResponseEntity<ApiResponse<ReviewTrashListResponse>> listTrash(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam String workspaceId,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false, defaultValue = "50") int limit
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                reviewTrashService.listTrash(userId, workspaceId, cursor, limit)));
    }
}
