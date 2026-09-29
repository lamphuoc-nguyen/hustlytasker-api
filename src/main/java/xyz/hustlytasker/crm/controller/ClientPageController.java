package xyz.hustlytasker.crm.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.ClientPageRequest;
import xyz.hustlytasker.crm.dto.response.ClientPageResponse;
import xyz.hustlytasker.crm.service.ClientPageService;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "CRM · Client pages", description = "Velox: \"+ New page\" — document và danh sách link thêm của một project")
public class ClientPageController {

    private static final String BASE = "/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/pages";

    private final ClientPageService clientPageService;
    private final RateLimitService rateLimitService;

    @GetMapping(BASE)
    @Operation(summary = "Các trang thêm của một project, cũ nhất trước")
    public ResponseEntity<ApiResponse<List<ClientPageResponse>>> getPages(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientPageService.getPages(userId, workspaceId, clientId)));
    }

    @PostMapping(BASE)
    @Operation(summary = "Thêm một trang (DOCUMENT hoặc LINKS), tối đa 20 trang mỗi project")
    public ResponseEntity<ApiResponse<ClientPageResponse>> createPage(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClientPageRequest request
    ) {
        requireWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                clientPageService.createPage(userId, workspaceId, clientId, request)));
    }

    @PutMapping(BASE + "/{pageId}")
    @Operation(summary = "Sửa tiêu đề / nội dung / nhóm của một trang")
    public ResponseEntity<ApiResponse<ClientPageResponse>> updatePage(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String pageId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClientPageRequest request
    ) {
        requireWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                clientPageService.updatePage(userId, workspaceId, clientId, pageId, request)));
    }

    @DeleteMapping(BASE + "/{pageId}")
    @Operation(summary = "Xoá một trang")
    public ResponseEntity<ApiResponse<Void>> deletePage(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String pageId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        requireWriteAllowed(userId);
        clientPageService.deletePage(userId, workspaceId, clientId, pageId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    // Small single-row edits — the same limiter as the project's links.
    private void requireWriteAllowed(String userId) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
