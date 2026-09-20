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
import xyz.hustlytasker.review.dto.response.ReviewExplorerMutationResponses;
import xyz.hustlytasker.review.dto.response.SignedUrlResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderChildrenResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderDetailResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderManifestResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderResponse;
import xyz.hustlytasker.review.dto.response.ReviewTreeResponse;
import xyz.hustlytasker.review.service.ReviewExplorerService;

/**
 * RV Giai đoạn G — File Explorer I (cây + thư mục) cho nhân viên. Không diagram; luồng tham khảo 9 route hệ cũ
 * {@code src/app/api/review/{tree,folders,items}}, hợp đồng theo Java (xem {@link ReviewExplorerService}). Giai đoạn H thêm
 * File Explorer II: batch tạo cây (H2), asset/version (H3, H5), copy (H6) và manifest tải thư mục (H7 — URL ký sẵn, không zip).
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

    @PostMapping("/api/v1/review/project-folders")
    @Operation(summary = "Velox: thư mục của một project (client / sub-client) — tra theo clientId, chưa có thì tạo ở gốc với tên "
            + "project (' (n)' khi trùng). Upload vào đây không tạo task. Mọi thành viên; khoá ghi theo gói.")
    public ResponseEntity<ApiResponse<ReviewFolderResponse>> ensureProjectFolder(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody EnsureProjectFolderRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.ensureProjectFolder(userId, request)));
    }

    @PostMapping("/api/v1/review/folders/batch")
    @Operation(summary = "RV H2: dựng cây thư mục khi kéo thả (paths 'a/b/c' — tự thêm mọi tiền tố; parentId vắng = gốc). Thư mục "
            + "con cùng tên (không phân biệt hoa thường) được DÙNG LẠI, không ' (n)'. > 250 đường dẫn ⇒ 1329; quá 20 cấp ⇒ 1318; "
            + "segment hỏng ⇒ 1315; cha không có ⇒ 1314. Một transaction. Trả map cách viết đường dẫn → folderId.")
    public ResponseEntity<ApiResponse<ReviewExplorerMutationResponses.FolderBatch>> createBatch(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateReviewFolderBatchRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.createFolderBatch(userId, request)));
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

    @GetMapping("/api/v1/review/folders/{folderId}/manifest")
    @Operation(summary = "RV H7: manifest tải cả thư mục — URL GET ký 900s (Content-Disposition giữ tên) cho head READY của mọi asset "
            + "sống trong cây con sống, relPath đã làm sạch + ' (n)' khi trùng. Không zip, không byte nào qua VPS. folderId='root' "
            + "kèm workspaceId = gốc. > 1000 tệp ⇒ 1335 (không cắt); 12 lượt / 10 phút ⇒ 429; không có / thùng rác / người ngoài "
            + "⇒ 1314. URL hết hạn ⇒ gọi lại manifest.")
    public ResponseEntity<ApiResponse<ReviewFolderManifestResponse>> manifest(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String folderId,
            @RequestParam(required = false) String workspaceId
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.getFolderManifest(userId, folderId, workspaceId)));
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

    @PatchMapping("/api/v1/review/assets/{assetId}")
    @Operation(summary = "RV H3: đổi tên asset — trim 1–255 không '/' (1315); va tên asset sống cùng thư mục ⇒ 1316 (không tự "
            + "đổi); CAS rowVersion ⇒ 1317; không có / thùng rác / không phải thành viên ⇒ 1314. Không reset-name (Q-RV-22). "
            + "Upload trùng tên sau này đi theo TÊN MỚI.")
    public ResponseEntity<ApiResponse<ReviewExplorerAssetResponse>> renameAsset(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId,
            @Valid @RequestBody RenameReviewAssetRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.renameAsset(userId, assetId, request)));
    }

    @GetMapping("/api/v1/review/assets/{assetId}/versions")
    @Operation(summary = "RV H3: asset + mọi version SỐNG (kể cả đang upload / FAILED), số lớn trước, current = head. Không URL ký; "
            + "video READY có playbackId + thumbnailToken. Không có / thùng rác / không phải thành viên ⇒ 1314.")
    public ResponseEntity<ApiResponse<ReviewAssetVersionsResponse>> listAssetVersions(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.listAssetVersions(userId, assetId)));
    }

    @GetMapping("/api/v1/review/versions/{versionId}/download-url")
    @Operation(summary = "RV H3: URL GET ký 900s tới bản gốc của một version, Content-Disposition attachment giữ tên tiếng Việt "
            + "(filename*). Version/asset không có / thùng rác / không phải thành viên ⇒ 1314; chưa READY ⇒ 1152.")
    public ResponseEntity<ApiResponse<SignedUrlResponse>> versionDownloadUrl(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.issueVersionDownloadUrl(userId, versionId)));
    }

    @PostMapping("/api/v1/review/versions/{versionId}/detach")
    @Operation(summary = "RV H5: tách một version sống thành asset mới cùng thư mục (tên = fileName, trùng ⇒ ' (n)' trước đuôi), "
            + "giữ versionNumber; comment đi theo version, link chia sẻ / đăng ký ở lại asset cũ. Asset chỉ còn 1 version sống ⇒ "
            + "1331; đang upload/nén ⇒ 1330; không có / thùng rác / người ngoài ⇒ 1314. Tách head ⇒ head asset cũ lùi, không "
            + "thu hồi link.")
    public ResponseEntity<ApiResponse<ReviewExplorerMutationResponses.Detach>> detachVersion(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(explorerService.detachVersion(userId, versionId)));
    }

    @PostMapping("/api/v1/review/assets/{assetId}/stack")
    @Operation(summary = "RV H5: gộp sourceAssetId vào asset trên path thành một chồng version — dời MỌI version của nguồn (kể cả "
            + "thùng rác) đánh số tiếp, dời đăng ký khách, xoá cứng nguồn. Trùng nhau / khác loại media / nguồn thuộc task khác "
            + "⇒ 1332; nguồn trong link chia sẻ ⇒ 1333; version đang chạy ⇒ 1330; CAS rowVersion đích ⇒ 1317; không có ⇒ 1314. "
            + "Head đích tiến lên ⇒ thu hồi link khách + task về A2 (Q-RV-20).")
    public ResponseEntity<ApiResponse<ReviewExplorerMutationResponses.Stack>> stackAssets(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId,
            @Valid @RequestBody StackReviewAssetsRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(explorerService.stackAssets(userId, assetId, request)));
    }

    @PostMapping("/api/v1/review/items/copy")
    @Operation(summary = "RV H6: copy thư mục/asset vào targetFolderId (vắng = gốc), DÙNG CHUNG media với head READY của nguồn "
            + "(r2Key/muxPlaybackId, muxAssetId null), version 1 AWAITING_REVIEW, không gắn task, không thu hồi link. Cấp đỉnh trùng "
            + "tên ⇒ ' (n)' (tệp: trước đuôi). Asset không có head READY ⇒ bỏ, trả trong skippedAssetIds. Gốc ⇒ 1320; vào chính nó / "
            + "con ⇒ 1319; > 500 thư mục + tệp ⇒ 1334; quá 20 cấp ⇒ 1318; mục không có ⇒ 1314; hạn mức theo từng version. Một "
            + "transaction.")
    public ResponseEntity<ApiResponse<ReviewExplorerMutationResponses.Copy>> copy(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CopyReviewItemsRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(explorerService.copyItems(userId, request)));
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
