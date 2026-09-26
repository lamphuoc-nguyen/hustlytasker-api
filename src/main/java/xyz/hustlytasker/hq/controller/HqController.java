package xyz.hustlytasker.hq.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.hq.dto.request.CreateHqBoardRequest;
import xyz.hustlytasker.hq.dto.request.CreateHqItemRequest;
import xyz.hustlytasker.hq.dto.request.HqFolderRequest;
import xyz.hustlytasker.hq.dto.request.HqStageRequest;
import xyz.hustlytasker.hq.dto.request.MoveHqItemRequest;
import xyz.hustlytasker.hq.dto.request.UpdateHqBoardRequest;
import xyz.hustlytasker.hq.dto.request.UpdateHqItemRequest;
import xyz.hustlytasker.hq.dto.request.SetHqBoardAccessRequest;
import xyz.hustlytasker.hq.dto.response.HqBoardAccessResponse;
import xyz.hustlytasker.hq.dto.response.HqBoardContentResponse;
import xyz.hustlytasker.hq.dto.response.HqBoardResponse;
import xyz.hustlytasker.hq.dto.response.HqFolderResponse;
import xyz.hustlytasker.hq.dto.response.HqItemResponse;
import xyz.hustlytasker.hq.dto.response.HqOverviewResponse;
import xyz.hustlytasker.hq.dto.response.HqStageResponse;
import xyz.hustlytasker.hq.service.HqService;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/profiles/{profileId}/hq")
@Tag(name = "HQ API", description = "Velox Headquarters — board nội bộ của agency, chỉ team (USER+), khách không vào được")
public class HqController {

    private final HqService hqService;

    @GetMapping
    @Operation(summary = "Thư mục + board của HQ (USER+)")
    public ResponseEntity<ApiResponse<HqOverviewResponse>> overview(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.overview(userId, profileId)));
    }

    @GetMapping("/boards/{boardId}")
    @Operation(summary = "Một board (USER+). Board của agency khác ⇒ 404 như không có")
    public ResponseEntity<ApiResponse<HqBoardResponse>> board(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.getBoard(userId, profileId, boardId)));
    }

    @PostMapping("/boards")
    @Operation(summary = "Tạo board (USER+), tối đa 200 / agency")
    public ResponseEntity<ApiResponse<HqBoardResponse>> createBoard(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateHqBoardRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.createBoard(userId, profileId, request)));
    }

    @PatchMapping("/boards/{boardId}")
    @Operation(summary = "Sửa tên / mô tả / thư mục của board (người tạo hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<HqBoardResponse>> updateBoard(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateHqBoardRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.updateBoard(userId, profileId, boardId, request)));
    }

    @DeleteMapping("/boards/{boardId}")
    @Operation(summary = "Xoá board (người tạo hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<Void>> deleteBoard(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        hqService.deleteBoard(userId, profileId, boardId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    // ─── VX-R14: ai mở được board này

    @GetMapping("/boards/{boardId}/access")
    @Operation(summary = "VX-R14: phạm vi của board + danh sách thành viên + những người luôn mở được (admin agency, "
            + "người tạo). Ai mở được board thì đọc được.")
    public ResponseEntity<ApiResponse<HqBoardAccessResponse>> boardAccess(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.boardAccess(userId, profileId, boardId)));
    }

    @PutMapping("/boards/{boardId}/access")
    @Operation(summary = "VX-R14: đặt phạm vi của board; memberIds thay cả danh sách (người tạo board hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<HqBoardAccessResponse>> setBoardAccess(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SetHqBoardAccessRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.setBoardAccess(userId, profileId, boardId, request)));
    }

    // ─── VX-D22: cột (stage) + item của một board

    @GetMapping("/boards/{boardId}/content")
    @Operation(summary = "Board + cột + item (USER+)")
    public ResponseEntity<ApiResponse<HqBoardContentResponse>> content(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.content(userId, profileId, boardId)));
    }

    @PostMapping("/boards/{boardId}/stages")
    @Operation(summary = "Thêm cột (người tạo board hoặc ADMIN+), tối đa 20 / board")
    public ResponseEntity<ApiResponse<HqStageResponse>> addStage(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody HqStageRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.addStage(userId, profileId, boardId, request)));
    }

    @PatchMapping("/stages/{stageId}")
    @Operation(summary = "Đổi tên cột (người tạo board hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<HqStageResponse>> renameStage(
            @PathVariable String profileId,
            @PathVariable String stageId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody HqStageRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.renameStage(userId, profileId, stageId, request)));
    }

    @DeleteMapping("/stages/{stageId}")
    @Operation(summary = "Xoá cột — item dồn sang cột bên cạnh; cột cuối cùng không xoá được (1376)")
    public ResponseEntity<ApiResponse<Void>> deleteStage(
            @PathVariable String profileId,
            @PathVariable String stageId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        hqService.deleteStage(userId, profileId, stageId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/boards/{boardId}/items")
    @Operation(summary = "Thêm item vào một cột (USER+). Tên bắt buộc — không tạo bản ghi 'Untitled'")
    public ResponseEntity<ApiResponse<HqItemResponse>> createItem(
            @PathVariable String profileId,
            @PathVariable String boardId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateHqItemRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.createItem(userId, profileId, boardId, request)));
    }

    @PatchMapping("/items/{itemId}")
    @Operation(summary = "Sửa item: tên / ghi chú / người phụ trách (USER+ — việc chung của team)")
    public ResponseEntity<ApiResponse<HqItemResponse>> updateItem(
            @PathVariable String profileId,
            @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateHqItemRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.updateItem(userId, profileId, itemId, request)));
    }

    @PostMapping("/items/{itemId}/move")
    @Operation(summary = "Kéo-thả: cột đích + vị trí trong cột (USER+)")
    public ResponseEntity<ApiResponse<HqItemResponse>> moveItem(
            @PathVariable String profileId,
            @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody MoveHqItemRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.moveItem(userId, profileId, itemId, request)));
    }

    @DeleteMapping("/items/{itemId}")
    @Operation(summary = "Xoá item (người tạo item hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<Void>> deleteItem(
            @PathVariable String profileId,
            @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        hqService.deleteItem(userId, profileId, itemId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/folders")
    @Operation(summary = "Tạo thư mục (USER+), tên không trùng trong agency, tối đa 50")
    public ResponseEntity<ApiResponse<HqFolderResponse>> createFolder(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody HqFolderRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.createFolder(userId, profileId, request)));
    }

    @PatchMapping("/folders/{folderId}")
    @Operation(summary = "Đổi tên thư mục (người tạo hoặc ADMIN+)")
    public ResponseEntity<ApiResponse<HqFolderResponse>> renameFolder(
            @PathVariable String profileId,
            @PathVariable String folderId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody HqFolderRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(hqService.renameFolder(userId, profileId, folderId, request)));
    }

    @DeleteMapping("/folders/{folderId}")
    @Operation(summary = "Xoá thư mục (người tạo hoặc ADMIN+) — board bên trong ra ngoài, không bị xoá")
    public ResponseEntity<ApiResponse<Void>> deleteFolder(
            @PathVariable String profileId,
            @PathVariable String folderId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        hqService.deleteFolder(userId, profileId, folderId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
