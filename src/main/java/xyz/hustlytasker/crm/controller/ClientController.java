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
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.service.ClientService;

import java.util.List;

/**
 * F15 Giai đoạn C — {@code CrmActions}: chỉ 2 trong 11 method có sequence coverage (checklist §1 D3),
 * xem javadoc {@link ClientService}.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "CRM · Client API", description = "F15: quản lý cây Client (root + sub-client) của một workspace")
public class ClientController {

    private final ClientService clientService;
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
}
