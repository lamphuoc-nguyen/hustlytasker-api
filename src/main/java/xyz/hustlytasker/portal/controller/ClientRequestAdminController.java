package xyz.hustlytasker.portal.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.portal.dto.request.RejectClientRequestRequest;
import xyz.hustlytasker.portal.dto.response.ClientRequestAcceptResponse;
import xyz.hustlytasker.portal.dto.response.ClientRequestDetailResponse;
import xyz.hustlytasker.portal.dto.response.ClientRequestSummaryResponse;
import xyz.hustlytasker.portal.service.ClientRequestActionsService;

/**
 * F10 · Client request inbox, cụm 2 (msg#22-52) — phía ADMIN, khác hẳn {@link PortalController} (khách
 * ẩn danh qua {@code /share/{token}}). Xác thực ở đây là {@code @AuthenticationPrincipal} + JWT, cùng
 * khuôn {@code TaskController}/{@code WorkspaceController}, không phải token trong path.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "F10 · Client request inbox", description = "Hộp thư yêu cầu khách hàng — /workspaces/{workspaceId}/client-requests")
public class ClientRequestAdminController {

    private final ClientRequestActionsService clientRequestActionsService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/client-requests")
    @Operation(summary = "F10 msg#22-28: liệt kê yêu cầu chưa xử lý (NEW/REVIEWING) của Workspace; ?status=REJECTED để xem "
            + "lại các yêu cầu đã từ chối (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<Page<ClientRequestSummaryResponse>>> list(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) ClientRequestStatus status,
            Pageable pageable
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                clientRequestActionsService.list(userId, workspaceId, status, pageable)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/client-requests/unread-count")
    @Operation(summary = "F10 A3: số yêu cầu chưa xử lý (badge) của Workspace (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<Long>> unreadCount(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                clientRequestActionsService.unreadCount(userId, workspaceId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/client-requests/{requestId}")
    @Operation(summary = "F10: chi tiết một yêu cầu kèm toàn bộ trường intake (rawFootage, refs, script, notes…) cho sheet "
            + "chi tiết của inbox (yêu cầu ADMIN+). Không có / workspace khác ⇒ PORTAL_CLIENT_REQUEST_NOT_FOUND.")
    public ResponseEntity<ApiResponse<ClientRequestDetailResponse>> get(
            @PathVariable String workspaceId,
            @PathVariable String requestId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                clientRequestActionsService.get(userId, workspaceId, requestId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/client-requests/{requestId}/accept")
    @Operation(summary = "F10 msg#29-41: duyệt yêu cầu — tạo Task mới (assigneeId null, Đang đợi giao) (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<ClientRequestAcceptResponse>> accept(
            @PathVariable String workspaceId,
            @PathVariable String requestId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                clientRequestActionsService.accept(userId, workspaceId, requestId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/client-requests/{requestId}/reject")
    @Operation(summary = "F10 msg#42-52: từ chối yêu cầu, kèm ghi chú tuỳ chọn (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<Void>> reject(
            @PathVariable String workspaceId,
            @PathVariable String requestId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody(required = false) RejectClientRequestRequest request
    ) {
        String note = request != null ? request.getNote() : null;
        clientRequestActionsService.reject(userId, workspaceId, requestId, note);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
