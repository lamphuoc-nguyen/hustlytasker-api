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
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.request.MoveClientRequest;
import xyz.hustlytasker.crm.dto.request.RenameClientRequest;
import xyz.hustlytasker.crm.dto.request.ReorderClientsRequest;
import xyz.hustlytasker.crm.dto.request.SetClientAcceptsRequestsRequest;
import xyz.hustlytasker.crm.dto.request.SetClientBriefRequest;
import xyz.hustlytasker.crm.dto.request.SetClientGroupRequest;
import xyz.hustlytasker.crm.dto.response.ClientBriefResponse;
import xyz.hustlytasker.crm.dto.response.ClientDetailResponse;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.dto.response.ClientTrashResponse;
import xyz.hustlytasker.crm.dto.response.RestoreClientResponse;
import xyz.hustlytasker.crm.service.ClientService;

import java.util.List;

/**
 * F15 Giai đoạn C/G — {@code CrmActions}: 7 trong 11 method có chữ ký (checklist §1 D3, Giai đoạn F/G thêm
 * 5), xem javadoc {@link ClientService}.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "CRM · Client API", description = "F15: quản lý cây Client (root + sub-client) của một workspace")
public class ClientController {

    private final ClientService clientService;
    private final xyz.hustlytasker.crm.service.BrandService brandService;
    private final xyz.hustlytasker.crm.service.SampleProjectService sampleProjectService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/crm/clients")
    @Operation(summary = "msg#1-8: danh sách client gốc + một cấp con, đã ACTIVE")
    public ResponseEntity<ApiResponse<List<ClientResponse>>> getClients(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientService.getClients(userId, workspaceId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/crm/clients")
    @Operation(summary = "msg#9-19: tạo Client mới (root hoặc sub-client), khoá advisory + chống trùng tên")
    public ResponseEntity<ApiResponse<ClientResponse>> createClient(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateClientRequest request
    ) {
        if (!rateLimitService.isCrmClientCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.createClient(userId, workspaceId, request)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/crm/sample-project")
    @Operation(summary = "VX-E03: the example brand + campaign + tasks (one per agency; returns the existing one)")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.crm.dto.response.SampleProjectResponse>> createSampleProject(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmClientCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(sampleProjectService.createSample(userId, workspaceId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/crm/clients/trash")
    @Operation(summary = "D11: danh sách phẳng client SOFT_DELETED, mới nhất trước")
    public ResponseEntity<ApiResponse<List<ClientTrashResponse>>> getTrashedClients(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientService.getTrashedClients(userId, workspaceId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}")
    @Operation(summary = "D11: chi tiết một client (mọi status) + subsidiaries 1 cấp + Project list")
    public ResponseEntity<ApiResponse<ClientDetailResponse>> getClientDetail(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientService.getClientDetail(userId, workspaceId, clientId)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}")
    @Operation(summary = "D8: soft-delete đệ quy toàn bộ subtree, idempotent")
    public ResponseEntity<ApiResponse<Void>> deleteClient(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmClientDeleteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        clientService.deleteClient(userId, workspaceId, clientId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/restore")
    @Operation(summary = "P6 B: khôi phục client và toàn bộ subtree đang trong thùng rác (nghịch đảo của xoá mềm)")
    public ResponseEntity<ApiResponse<RestoreClientResponse>> restoreClient(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmClientRestoreAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientService.restoreClient(userId, workspaceId, clientId)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/permanent")
    @Operation(summary = "D10: xoá vĩnh viễn, chặn nếu còn con ACTIVE (D6) hoặc còn Invoice")
    public ResponseEntity<ApiResponse<Void>> permanentlyDeleteClient(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmClientPermanentDeleteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        clientService.permanentlyDeleteClient(userId, workspaceId, clientId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/move")
    @Operation(summary = "Drag-and-drop: chuyển một client (gốc hoặc sub-client) sang làm con của một client gốc khác")
    public ResponseEntity<ApiResponse<ClientResponse>> moveClient(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody MoveClientRequest request
    ) {
        if (!rateLimitService.isCrmClientMoveAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientService.moveClient(userId, workspaceId, clientId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/reorder")
    @Operation(summary = "Drag-and-drop: sắp lại thứ tự hiển thị của các client gốc")
    public ResponseEntity<ApiResponse<List<ClientResponse>>> reorderClients(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ReorderClientsRequest request
    ) {
        if (!rateLimitService.isCrmClientReorderAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.reorderClients(userId, workspaceId, request.getOrderedIds())));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}")
    @Operation(summary = "Đổi tên một client — chỉ đổi name, xem javadoc ClientService#renameClient")
    public ResponseEntity<ApiResponse<ClientResponse>> renameClient(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody RenameClientRequest request
    ) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.renameClient(userId, workspaceId, clientId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/accepts-requests")
    @Operation(summary = "Bật/tắt nhận yêu cầu công việc mới từ portal của một client — xem javadoc ClientService#setAcceptsRequests")
    public ResponseEntity<ApiResponse<ClientResponse>> setAcceptsRequests(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SetClientAcceptsRequestsRequest request
    ) {
        // Single-field edit, shares rename's limiter — same precedent as swapWithParent reusing move's.
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.setAcceptsRequests(userId, workspaceId, clientId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/group")
    @Operation(summary = "Xếp một client gốc vào nhóm sidebar (RETAINER/ONE_OFF), hoặc bỏ nhóm với group = null")
    public ResponseEntity<ApiResponse<ClientResponse>> setClientGroup(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody SetClientGroupRequest request
    ) {
        // Single-field edit, shares rename's limiter — same precedent as setAcceptsRequests.
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.setClientGroup(userId, workspaceId, clientId, request)));
    }

    @PostMapping(value = "/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/logo",
            consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "VX-E01: a brand's (or campaign's) image — 512x512 WebP, 5 MB max")
    public ResponseEntity<ApiResponse<ClientResponse>> uploadClientLogo(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file
    ) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(brandService.uploadLogo(userId, workspaceId, clientId, file)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/logo")
    @Operation(summary = "VX-E01: remove the image (initials show instead)")
    public ResponseEntity<ApiResponse<ClientResponse>> removeClientLogo(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(brandService.removeLogo(userId, workspaceId, clientId)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/brand-kind")
    @Operation(summary = "VX-E01: CLIENT or INTERNAL (brands only; INTERNAL refused while portal links are live — 1395)")
    public ResponseEntity<ApiResponse<ClientResponse>> setBrandKind(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody java.util.Map<String, String> body
    ) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        xyz.hustlytasker.client.entity.BrandKind kind;
        try {
            kind = xyz.hustlytasker.client.entity.BrandKind.valueOf(String.valueOf(body.get("kind")));
        } catch (IllegalArgumentException e) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        return ResponseEntity.ok(ApiResponse.success(brandService.setBrandKind(userId, workspaceId, clientId, kind)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/brief")
    @Operation(summary = "Brief của một project (rich-text), null nếu chưa có")
    public ResponseEntity<ApiResponse<ClientBriefResponse>> getBrief(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientService.getBrief(userId, workspaceId, clientId)));
    }

    @PutMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/brief")
    @Operation(summary = "Thay brief của một project; brief rỗng/null = xoá")
    public ResponseEntity<ApiResponse<ClientBriefResponse>> setBrief(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SetClientBriefRequest request
    ) {
        // Single-field edit, shares rename's limiter — same precedent as setAcceptsRequests.
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientService.setBrief(userId, workspaceId, clientId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/swap-with-parent")
    @Operation(summary = "Drag-and-drop: đổi chỗ một sub-client với chính client cha của nó (chỉ khi cha không còn con nào khác)")
    public ResponseEntity<ApiResponse<ClientResponse>> swapWithParent(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmClientMoveAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientService.swapWithParent(userId, workspaceId, clientId)));
    }
}
