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
import xyz.hustlytasker.crm.dto.request.SetShareLinkPassphraseRequest;
import xyz.hustlytasker.crm.dto.request.ShareLinkAccessRequest;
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
            // VX-D28 — optional: role, expiry and a guest to email it to. No body = Approver, never expires.
            @Valid @RequestBody(required = false) ShareLinkAccessRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmShareLinkCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                shareLinkAdminService.createClientShareLink(userId, workspaceId, clientId, request)));
    }

    @PutMapping("/api/v1/workspaces/{workspaceId}/crm/share-links/{linkId}/access")
    @Operation(summary = "VX-D28: change an active link's role (VIEWER/COMMENTER/APPROVER) and expiry, counted from now")
    public ResponseEntity<ApiResponse<ClientShareLinkResponse>> updateClientShareLinkAccess(
            @PathVariable String workspaceId,
            @PathVariable String linkId,
            @Valid @RequestBody ShareLinkAccessRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmShareLinkRevokeAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                shareLinkAdminService.updateClientShareLinkAccess(userId, workspaceId, linkId, request)));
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

    /**
     * H7 — đặt hoặc gỡ mật khẩu của một link. {@code PUT} chứ không {@code POST} vì thao tác là
     * <b>idempotent và ghi đè</b>: gọi hai lần cùng một mật khẩu cho ra đúng một trạng thái, và body
     * rỗng nghĩa là "không có mật khẩu" chứ không phải "không làm gì".
     *
     * <p>Dùng lại limiter của {@code revoke} thay vì mint bucket thứ ba: cả hai đều là thao tác quản trị
     * hiếm trên cùng một tài nguyên, cùng một người gọi đã xác thực. Một bucket riêng ở đây chỉ nới trần
     * tổng cho cùng một người mà không bảo vệ thêm gì.
     */
    @PutMapping("/api/v1/workspaces/{workspaceId}/crm/share-links/{linkId}/passphrase")
    @Operation(summary = "H7: đặt mật khẩu cho link duyệt. Body rỗng/thiếu passphrase = GỠ mật khẩu. "
            + "Token mở khoá đã phát KHÔNG bị thu hồi theo — muốn cắt ngay thì dùng /revoke.")
    public ResponseEntity<ApiResponse<Void>> setClientShareLinkPassphrase(
            @PathVariable String workspaceId,
            @PathVariable String linkId,
            @Valid @RequestBody(required = false) SetShareLinkPassphraseRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmShareLinkRevokeAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        shareLinkAdminService.setClientShareLinkPassphrase(userId, workspaceId, linkId,
                request == null ? null : request.getPassphrase());
        return ResponseEntity.ok(ApiResponse.success(null));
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
