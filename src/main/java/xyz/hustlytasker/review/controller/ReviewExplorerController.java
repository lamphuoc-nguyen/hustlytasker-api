package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.GroupReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.MoveReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewFolderRequest;
import xyz.hustlytasker.review.dto.response.ReviewExplorerMutationResponses;
import xyz.hustlytasker.review.dto.response.ReviewFolderChildrenResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderDetailResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderResponse;
import xyz.hustlytasker.review.dto.response.ReviewTreeResponse;
import xyz.hustlytasker.review.service.ReviewExplorerService;

/**
 * RV Giai đoạn G — File Explorer I (cây + thư mục) cho nhân viên. Không diagram; luồng tham khảo 9 route hệ cũ
 * {@code src/app/api/review/{tree,folders,items}}, hợp đồng theo Java (xem {@link ReviewExplorerService}). Manifest và batch
 * tạo cây khi upload thư mục dời sang Giai đoạn H cùng zip và đích upload.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Explorer API", description = "RV G: cây thư mục review")
public class ReviewExplorerController {

    private final ReviewExplorerService explorerService;

    @GetMapping("/api/v1/review/tree")
    @Operation(summary = "RV G2: mọi thư mục sống của workspace (gồm gốc), sắp tên, kèm hasChildren. > 2000 thư mục ⇒ 1321. "
            + "Mọi thành viên, không đòi ACTIVE.")
    public ResponseEntity<ApiResponse<ReviewTreeResponse>> tree(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam String workspaceId
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.getTree(userId, workspaceId)));
    }

    @PostMapping("/api/v1/review/folders")
    @Operation(summary = "RV G3: tạo thư mục (parentId vắng = gốc). Tên trim 1–255 không '/' (1315); trùng tên ⇒ tự thêm ' (n)'; "
            + "lồng > 20 cấp ⇒ 1318; cha không có ⇒ 1314.")
    public ResponseEntity<ApiResponse<ReviewFolderResponse>> create(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateReviewFolderRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(explorerService.createFolder(userId, request)));
    }

    @GetMapping("/api/v1/review/folders/{folderId}")
    @Operation(summary = "RV G3: thư mục + breadcrumb tổ tiên (từ gốc xuống, không gồm chính nó). Không có / thùng rác / "
            + "không phải thành viên ⇒ 1314.")
    public ResponseEntity<ApiResponse<ReviewFolderDetailResponse>> get(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String folderId
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.getFolder(userId, folderId)));
    }

    @PatchMapping("/api/v1/review/folders/{folderId}")
    @Operation(summary = "RV G3: đổi tên — va tên anh em ⇒ 1316 (không tự đổi tên); CAS rowVersion ⇒ 1317; gốc ⇒ 1320. "
            + "Viết lại path cả cây con.")
    public ResponseEntity<ApiResponse<ReviewFolderResponse>> rename(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String folderId,
            @Valid @RequestBody RenameReviewFolderRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.renameFolder(userId, folderId, request)));
    }

    @GetMapping("/api/v1/review/folders/{folderId}/children")
    @Operation(summary = "RV G4: thư mục con (trang đầu) + asset phân trang keyset. folderId='root' kèm workspaceId = gốc. "
            + "sort name|createdAt|status|duration|sizeBytes|uploader|commentCount, dir asc|desc, limit 1–200 (mặc định 60), "
            + "cursor hỏng/lệch sort ⇒ 1322.")
    public ResponseEntity<ApiResponse<ReviewFolderChildrenResponse>> children(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String folderId,
            @RequestParam(required = false) String workspaceId,
            @RequestParam(required = false, defaultValue = "createdAt") String sort,
            @RequestParam(required = false, defaultValue = "desc") String dir,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false, defaultValue = "60") int limit
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                explorerService.getChildren(userId, folderId, workspaceId, sort, dir, cursor, limit)));
    }

    @PostMapping("/api/v1/review/folders/{folderId}/ungroup")
    @Operation(summary = "RV G7: gỡ nhóm — asset về thư mục cha, thư mục bị xoá. Người tạo hoặc admin (1325); gốc ⇒ 1320; còn "
            + "thư mục con kể cả trong thùng rác ⇒ 1323; đang trong link chia sẻ ⇒ 1324; va tên ở cha ⇒ 1316.")
    public ResponseEntity<ApiResponse<ReviewExplorerMutationResponses.Ungroup>> ungroup(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String folderId
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.ungroupFolder(userId, folderId)));
    }

    @PostMapping("/api/v1/review/items/move")
    @Operation(summary = "RV G8: di chuyển thư mục/asset (targetFolderId vắng = gốc). Chu trình ⇒ 1319; > 20 cấp ⇒ 1318; va tên "
            + "⇒ 1316 cả mẻ; CAS rowVersion từng mục ⇒ 1317 (rollback cả mẻ).")
    public ResponseEntity<ApiResponse<ReviewExplorerMutationResponses.Move>> move(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody MoveReviewItemsRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.moveItems(userId, request)));
    }

    @PostMapping("/api/v1/review/items/group")
    @Operation(summary = "RV G7: gom 2–200 asset CÙNG một thư mục vào thư mục mới (1326 nếu không); tên trùng ⇒ tự thêm ' (n)'. "
            + "Một transaction.")
    public ResponseEntity<ApiResponse<ReviewExplorerMutationResponses.Group>> group(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody GroupReviewItemsRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(explorerService.groupItems(userId, request)));
    }
}
