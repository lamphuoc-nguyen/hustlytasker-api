package xyz.hustlytasker.crm.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.response.ClientShareLinkResponse;
import xyz.hustlytasker.crm.service.ShareLinkAdminService;

import java.util.List;

/**
 * F15 Giai đoạn C — {@code ShareLinkActions}: {@code createClientShareLink}/{@code revokeClientShareLink}/
 * {@code listClientShareLinks}, xem javadoc {@link ShareLinkAdminService} cho D1/D4.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "CRM · Share link API", description = "F15: phát hành/thu hồi/liệt kê ClientShareLink phía admin")
public class ClientShareLinkAdminController {

    private final ShareLinkAdminService shareLinkAdminService;
    private final RateLimitService rateLimitService;

    @PostMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/share-links")
    @Operation(summary = "msg#20-31: tạo ClientShareLink mới, url raw token chỉ hiện đúng 1 lần")
    public ResponseEntity<ApiResponse<ClientShareLinkResponse>> createClientShareLink(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmShareLinkCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                shareLinkAdminService.createClientShareLink(userId, workspaceId, clientId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/share-links")
    @Operation(summary = "listClientShareLinks: liệt kê link của một client, mới nhất trước")
    public ResponseEntity<ApiResponse<List<ClientShareLinkResponse>>> listClientShareLinks(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                shareLinkAdminService.listClientShareLinks(userId, workspaceId, clientId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/crm/share-links/{linkId}/revoke")
    @Operation(summary = "msg#32-41: thu hồi hiệu lực NGAY LẬP TỨC")
    public ResponseEntity<ApiResponse<Void>> revokeClientShareLink(
            @PathVariable String workspaceId,
            @PathVariable String linkId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmShareLinkRevokeAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        shareLinkAdminService.revokeClientShareLink(userId, workspaceId, linkId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
