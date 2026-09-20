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
import xyz.hustlytasker.crm.dto.request.ClientLinkRequest;
import xyz.hustlytasker.crm.dto.response.ClientLinkResponse;
import xyz.hustlytasker.crm.service.ClientLinkService;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "CRM · Client links", description = "Velox: link & tài nguyên ngoài của một project (client / sub-client)")
public class ClientLinkController {

    private static final String BASE = "/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/links";

    private final ClientLinkService clientLinkService;
    private final RateLimitService rateLimitService;

    @GetMapping(BASE)
    @Operation(summary = "Danh sách link của một project, cũ nhất trước")
    public ResponseEntity<ApiResponse<List<ClientLinkResponse>>> getLinks(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientLinkService.getLinks(userId, workspaceId, clientId)));
    }

    @PostMapping(BASE)
    @Operation(summary = "Thêm link (http/https), tối đa 50 link mỗi project")
    public ResponseEntity<ApiResponse<ClientLinkResponse>> createLink(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClientLinkRequest request
    ) {
        requireWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                clientLinkService.createLink(userId, workspaceId, clientId, request)));
    }

    @PutMapping(BASE + "/{linkId}")
    @Operation(summary = "Sửa url / nhãn / quyền của một link")
    public ResponseEntity<ApiResponse<ClientLinkResponse>> updateLink(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String linkId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClientLinkRequest request
    ) {
        requireWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                clientLinkService.updateLink(userId, workspaceId, clientId, linkId, request)));
    }

    @DeleteMapping(BASE + "/{linkId}")
    @Operation(summary = "Xoá một link")
    public ResponseEntity<ApiResponse<Void>> deleteLink(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String linkId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        requireWriteAllowed(userId);
        clientLinkService.deleteLink(userId, workspaceId, clientId, linkId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    // Small single-row edits — share rename's limiter, same precedent as setAcceptsRequests/setClientGroup.
    private void requireWriteAllowed(String userId) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
