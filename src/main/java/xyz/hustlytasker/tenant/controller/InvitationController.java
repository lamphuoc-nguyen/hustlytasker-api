package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.dto.response.AcceptInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/invitations")
@RequiredArgsConstructor
@Tag(name = "Invitation API", description = "Chấp nhận/từ chối lời mời tham gia Workspace (F03 Giai đoạn C)")
public class InvitationController {

    private final WorkspaceInvitationService workspaceInvitationService;

    @GetMapping("/me")
    @Operation(summary = "C3: Danh sách lời mời đang PENDING và chưa hết hạn của caller")
    public ResponseEntity<ApiResponse<List<WorkspaceInvitationResponse>>> getMyPendingInvitations(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<WorkspaceInvitationResponse> response = workspaceInvitationService.getMyPendingInvitations(userId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{invitationId}/accept")
    @Operation(summary = "C1: Chấp nhận lời mời — CAS chống race, tạo WorkspaceMember + ProfileAccess")
    public ResponseEntity<ApiResponse<AcceptInvitationResponse>> acceptInvitation(
            @PathVariable String invitationId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        AcceptInvitationResponse response = workspaceInvitationService.acceptInvitation(userId, invitationId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{invitationId}/decline")
    @Operation(summary = "C2: Từ chối lời mời")
    public ResponseEntity<ApiResponse<Void>> declineInvitation(
            @PathVariable String invitationId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        workspaceInvitationService.declineInvitation(userId, invitationId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
