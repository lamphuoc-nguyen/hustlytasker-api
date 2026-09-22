package xyz.hustlytasker.hq.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.hq.dto.request.HqCommentRequest;
import xyz.hustlytasker.hq.dto.request.InitiateHqFileRequest;
import xyz.hustlytasker.hq.dto.request.SaveHqDocumentRequest;
import xyz.hustlytasker.hq.dto.response.HqActivityResponse;
import xyz.hustlytasker.hq.dto.response.HqAnnounceResponse;
import xyz.hustlytasker.hq.dto.response.HqBoardFileResponse;
import xyz.hustlytasker.hq.dto.response.HqCommentResponse;
import xyz.hustlytasker.hq.dto.response.HqDocumentSavedResponse;
import xyz.hustlytasker.hq.dto.response.HqFileResponse;
import xyz.hustlytasker.hq.dto.response.HqFileUploadResponse;
import xyz.hustlytasker.hq.dto.response.HqItemDetailResponse;
import xyz.hustlytasker.hq.service.HqItemService;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/profiles/{profileId}/hq")
@Tag(name = "HQ Item API", description = "Velox — trang item HQ: tài liệu, bình luận, file, lịch sử, thông báo team")
public class HqItemController {

    private final HqItemService hqItemService;

    @GetMapping("/items/{itemId}")
    @Operation(summary = "Item + board + cột + tài liệu (USER+)")
    public ResponseEntity<ApiResponse<HqItemDetailResponse>> detail(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.detail(userId, profileId, itemId)));
    }

    @PutMapping("/items/{itemId}/document")
    @Operation(summary = "Lưu tài liệu (autosave, CAS theo baseVersion — lệch ⇒ 1378). KHÔNG gửi thông báo")
    public ResponseEntity<ApiResponse<HqDocumentSavedResponse>> saveDocument(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SaveHqDocumentRequest request) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.saveDocument(userId, profileId, itemId, request)));
    }

    @PostMapping("/items/{itemId}/announce")
    @Operation(summary = "Notify team: báo người liên quan rằng tài liệu đã đổi. Không có gì mới ⇒ 1379")
    public ResponseEntity<ApiResponse<HqAnnounceResponse>> announce(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.announce(userId, profileId, itemId)));
    }

    @GetMapping("/items/{itemId}/comments")
    @Operation(summary = "Bình luận của item, cũ nhất trước (USER+)")
    public ResponseEntity<ApiResponse<List<HqCommentResponse>>> comments(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.comments(userId, profileId, itemId)));
    }

    @PostMapping("/items/{itemId}/comments")
    @Operation(summary = "Thêm bình luận (USER+)")
    public ResponseEntity<ApiResponse<HqCommentResponse>> addComment(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody HqCommentRequest request) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.addComment(userId, profileId, itemId, request)));
    }

    @DeleteMapping("/comments/{commentId}")
    @Operation(summary = "Xoá bình luận (tác giả hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<Void>> deleteComment(
            @PathVariable String profileId, @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        hqItemService.deleteComment(userId, profileId, commentId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/items/{itemId}/history")
    @Operation(summary = "Lịch sử item, mới nhất trước, 100 dòng (USER+)")
    public ResponseEntity<ApiResponse<List<HqActivityResponse>>> history(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.history(userId, profileId, itemId)));
    }

    @GetMapping("/items/{itemId}/files")
    @Operation(summary = "File của item (USER+)")
    public ResponseEntity<ApiResponse<List<HqFileResponse>>> files(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.files(userId, profileId, itemId)));
    }

    @GetMapping("/boards/{boardId}/files")
    @Operation(summary = "VX-E20 — tab Files của board: mọi file trên các item của board, kèm item (USER+)")
    public ResponseEntity<ApiResponse<List<HqBoardFileResponse>>> boardFiles(
            @PathVariable String profileId, @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.boardFiles(userId, profileId, boardId)));
    }

    @PostMapping("/items/{itemId}/files")
    @Operation(summary = "Xin vé tải file lên (USER+) — tối đa 200 MB, 50 file / item, tính vào dung lượng gói")
    public ResponseEntity<ApiResponse<HqFileUploadResponse>> initiateFile(
            @PathVariable String profileId, @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody InitiateHqFileRequest request) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.initiateFile(userId, profileId, itemId, request)));
    }

    @PostMapping("/files/{fileId}/complete")
    @Operation(summary = "Xác nhận file đã tải lên xong (người tải)")
    public ResponseEntity<ApiResponse<HqFileResponse>> completeFile(
            @PathVariable String profileId, @PathVariable String fileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(hqItemService.completeFile(userId, profileId, fileId)));
    }

    @GetMapping("/files/{fileId}/download-url")
    @Operation(summary = "Link tải file ngắn hạn (USER+)")
    public ResponseEntity<ApiResponse<Map<String, String>>> downloadUrl(
            @PathVariable String profileId, @PathVariable String fileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(Map.of("url", hqItemService.fileDownloadUrl(userId, profileId, fileId))));
    }

    @DeleteMapping("/files/{fileId}")
    @Operation(summary = "Xoá file (người tải hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<Void>> deleteFile(
            @PathVariable String profileId, @PathVariable String fileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        hqItemService.deleteFile(userId, profileId, fileId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
