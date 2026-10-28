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
import xyz.hustlytasker.crm.dto.request.SetClientRequireLinkPasswordRequest;
import xyz.hustlytasker.crm.dto.request.SetClientBriefRequest;
import xyz.hustlytasker.crm.dto.request.BrandFolderRequest;
import xyz.hustlytasker.crm.dto.request.SetBrandFolderRequest;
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

    @GetMapping("/api/v1/workspaces/{workspaceId}/crm/clients/available")
    @Operation(summary = "Add existing picker: the profile directory, including empty unfiled projects; ADMIN + Profile ADMIN")
    public ResponseEntity<ApiResponse<List<ClientResponse>>> availableClients(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(clientService.getAvailableClients(userId, workspaceId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/include")
    @Operation(summary = "Include one existing brand/project in this folder, preserving the original identity and content")
    public ResponseEntity<ApiResponse<ClientResponse>> includeClient(
            @PathVariable String workspaceId, @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(clientService.includeClient(userId, workspaceId, clientId)));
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

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/require-link-password")
    @Operation(summary = "VX-R08 — bật/tắt luật 'link của brand này phải có mật khẩu' (ADMIN của profile)")
    public ResponseEntity<ApiResponse<ClientResponse>> setRequireLinkPassword(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SetClientRequireLinkPasswordRequest request
    ) {
        // Single-field edit, shares rename's limiter — same precedent as accepts-requests.
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.setRequireLinkPassword(userId, workspaceId, clientId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/timeline")
    @Operation(summary = "VX-NAV-TIMELINE: đặt khoảng ngày riêng của project (cả hai null = tự động theo deadline task)")
    public ResponseEntity<ApiResponse<ClientResponse>> setClientTimeline(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody xyz.hustlytasker.crm.dto.request.SetClientTimelineRequest request
    ) {
        // Single-field edit, shares rename's limiter — same precedent as setClientGroup.
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.setClientTimeline(userId, workspaceId, clientId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/stage")
    @Operation(summary = "V60: đặt giai đoạn của project trên Project Level View (null = đọc theo task)")
    public ResponseEntity<ApiResponse<ClientResponse>> setClientStage(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody xyz.hustlytasker.crm.dto.request.SetClientStageRequest request
    ) {
        // Single-field edit, shares rename's limiter — same precedent as setClientTimeline.
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.setClientStage(userId, workspaceId, clientId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/brand-folder")
    @Operation(summary = "V57: xếp một brand vào folder sidebar, hoặc đưa về cấp gốc với brandFolderId = null")
    public ResponseEntity<ApiResponse<ClientResponse>> setBrandFolder(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody SetBrandFolderRequest request
    ) {
        // Single-field edit, shares rename's limiter — same precedent as setAcceptsRequests.
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.setBrandFolder(userId, workspaceId, clientId, request)));
    }

    // ── Brand folders (V57) ───────────────────────────────────────────────────────

    @GetMapping("/api/v1/workspaces/{workspaceId}/crm/brand-folders")
    @Operation(summary = "V57: các folder brand của agency, theo thứ tự hiển thị trên cây")
    public ResponseEntity<ApiResponse<java.util.List<xyz.hustlytasker.crm.dto.response.BrandFolderResponse>>>
            getBrandFolders(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientService.getBrandFolders(userId, workspaceId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/crm/brand-folders")
    @Operation(summary = "V57: tạo folder brand (tên duy nhất trong agency, tối đa 50 folder)")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.crm.dto.response.BrandFolderResponse>> createBrandFolder(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BrandFolderRequest request
    ) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.createBrandFolder(userId, workspaceId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/crm/brand-folders/{folderId}")
    @Operation(summary = "V57: đổi tên folder brand")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.crm.dto.response.BrandFolderResponse>> renameBrandFolder(
            @PathVariable String workspaceId,
            @PathVariable String folderId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BrandFolderRequest request
    ) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientService.renameBrandFolder(userId, workspaceId, folderId, request)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/crm/brand-folders/{folderId}")
    @Operation(summary = "V57: xoa folder brand - chi cai tieu de; brand ben trong quay ve cap goc")
    public ResponseEntity<ApiResponse<Void>> deleteBrandFolder(
            @PathVariable String workspaceId,
            @PathVariable String folderId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isCrmClientRenameAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        clientService.deleteBrandFolder(userId, workspaceId, folderId);
        return ResponseEntity.ok(ApiResponse.success(null));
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
    @Operation(summary = "Thay brief của project trong workspace này (CAS theo baseRevision, 1616 khi lệch); brief rỗng/null = xoá")
    public ResponseEntity<ApiResponse<ClientBriefResponse>> setBrief(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SetClientBriefRequest request
    ) {
        // Video review R3 (V01): autosave — its own, larger limiter (rename's 30/h would stop a writer mid-sentence).
        if (!rateLimitService.isProjectBriefSaveAllowed(userId)) {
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

    /**
     * Video review R3 (V01) — a stale Brief save: 409 / 1616 with the CURRENT brief as {@code data} (its revision, content and
     * who saved it), so the editor can offer "Keep mine" / "Use theirs" without another round trip. Handled here, ahead of
     * the global handler, because only this route carries a body on its error.
     */
    @ExceptionHandler(xyz.hustlytasker.crm.service.BriefRevisionConflictException.class)
    public ResponseEntity<ApiResponse<ClientBriefResponse>> onBriefRevisionConflict(
            xyz.hustlytasker.crm.service.BriefRevisionConflictException ex) {
        return ResponseEntity.status(ex.getErrorCode().getHttpStatus())
                .body(ApiResponse.<ClientBriefResponse>builder()
                        .code(ex.getErrorCode().getCode())
                        .message(ex.getMessage())
                        .data(ex.getCurrent())
                        .build());
    }
}
