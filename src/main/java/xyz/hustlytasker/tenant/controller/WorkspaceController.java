package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.dto.request.ChangeMemberRoleRequest;
import xyz.hustlytasker.tenant.dto.request.InviteToWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.request.RenameWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.request.ToggleMarketplaceRequest;
import xyz.hustlytasker.tenant.dto.response.AssignableOutsiderResponse;
import xyz.hustlytasker.tenant.dto.response.InviteToWorkspaceResponse;
import xyz.hustlytasker.tenant.dto.response.LandingResponse;
import xyz.hustlytasker.tenant.dto.response.MarketplaceStatusResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;
import xyz.hustlytasker.tenant.service.WorkspaceService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/workspaces")
@RequiredArgsConstructor
@Tag(name = "Workspace API", description = "Quản lý Workspace và điều hướng landing page")
public class WorkspaceController {

    private final WorkspaceService workspaceService;
    private final WorkspaceInvitationService workspaceInvitationService;
    private final xyz.hustlytasker.tenant.service.FolderAssigneeService folderAssigneeService;

    @GetMapping("/landing")
    @Operation(summary = "Xác định Workspace landing của user trong 1 Profile (theo role cao nhất)")
    public ResponseEntity<ApiResponse<LandingResponse>> getLanding(
            @RequestParam String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        LandingResponse response = workspaceService.getLanding(userId, profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{workspaceId}/members")
    @Operation(summary = "Liệt kê thành viên Workspace (yêu cầu là thành viên)")
    public ResponseEntity<ApiResponse<List<WorkspaceMemberResponse>>> getMembers(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<WorkspaceMemberResponse> response = workspaceService.getMembers(userId, workspaceId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{workspaceId}/assignable-outsiders")
    @Operation(summary = "Thành viên Agency chưa ở trong Workspace này — giao task cho họ sẽ tự thêm họ vào Workspace với vai Editor. ADMIN+")
    public ResponseEntity<ApiResponse<java.util.List<AssignableOutsiderResponse>>> getAssignableOutsiders(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(folderAssigneeService.outsiders(userId, workspaceId)));
    }

    @PatchMapping("/{workspaceId}")
    @Operation(summary = "AF D1: Đổi tên Workspace (ADMIN+). Luật tên như lúc tạo (1–100 ký tự); trùng tên với Workspace ACTIVE khác " +
            "trong Profile ⇒ 1107; Workspace không ACTIVE ⇒ 1109; tên không đổi ⇒ trả nguyên trạng")
    public ResponseEntity<ApiResponse<WorkspaceResponse>> renameWorkspace(
            @PathVariable String workspaceId,
            @Valid @RequestBody RenameWorkspaceRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        WorkspaceResponse response = workspaceService.renameWorkspace(userId, workspaceId, request.getName());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @DeleteMapping("/{workspaceId}")
    @Operation(summary = "Xoá mềm Workspace (chỉ OWNER), khôi phục được trong 30 ngày")
    public ResponseEntity<ApiResponse<Void>> deleteWorkspace(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        workspaceService.deleteWorkspace(userId, workspaceId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{workspaceId}/restore")
    @Operation(summary = "Khôi phục Workspace đã xoá mềm (chỉ OWNER, trong cửa sổ 30 ngày)")
    public ResponseEntity<ApiResponse<Void>> restoreWorkspace(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        workspaceService.restoreWorkspace(userId, workspaceId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    // (POST /{workspaceId}/rollover removed — payroll period round A, KE-HOACH-KY-LUONG §2.7 / Q7.)

    @PostMapping("/{workspaceId}/invitations")
    @Operation(summary = "B2: Mời user (theo email/username) vào Workspace — yêu cầu ADMIN+, direct-add nếu cùng Profile, ngược lại tạo lời mời PENDING")
    public ResponseEntity<ApiResponse<InviteToWorkspaceResponse>> inviteToWorkspace(
            @PathVariable String workspaceId,
            @Valid @RequestBody InviteToWorkspaceRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        InviteToWorkspaceResponse response = workspaceInvitationService.inviteToWorkspace(userId, workspaceId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{workspaceId}/invitations/{invitationId}/revoke")
    @Operation(summary = "B3: Thu hồi 1 lời mời đang PENDING (ADMIN+), idempotent nếu đã xử lý")
    public ResponseEntity<ApiResponse<Void>> revokeInvitation(
            @PathVariable String workspaceId,
            @PathVariable String invitationId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        workspaceInvitationService.revokeInvitation(userId, workspaceId, invitationId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PatchMapping("/{workspaceId}/members/{userId}/role")
    @Operation(summary = "D1: Đổi role của 1 thành viên Workspace (ADMIN+), chặn hạ role nếu target là OWNER duy nhất còn lại; nâng lên " +
            "ADMIN/OWNER đòi Profile OWNER. AF D4 — chuyển riêng một Workspace là hai lượt gọi: nâng người nhận lên OWNER, rồi tự hạ mình " +
            "xuống ADMIN (không lượt nào để Workspace còn 0 OWNER). Chuyển cả Profile, kéo theo mọi Workspace đang sở hữu: " +
            "POST /api/v1/profiles/{profileId}/ownership-transfer")
    public ResponseEntity<ApiResponse<Void>> changeMemberRole(
            @PathVariable String workspaceId,
            @PathVariable String userId,
            @Valid @RequestBody ChangeMemberRoleRequest request,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        workspaceService.changeMemberRole(callerId, workspaceId, userId, request.getRole());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @DeleteMapping("/{workspaceId}/members/{userId}")
    @Operation(summary = "D2: Xoá thẳng 1 thành viên khỏi Workspace (ADMIN+), chặn nếu target là OWNER duy nhất còn lại. "
            + "Payroll period: data.unpaidPay = phần lương thành viên đó chưa được trả (cảnh báo, không chặn)")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.tenant.dto.response.RemoveMemberResponse>> removeMember(
            @PathVariable String workspaceId,
            @PathVariable String userId,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        return ResponseEntity.ok(ApiResponse.success(workspaceService.removeMember(callerId, workspaceId, userId)));
    }

    @GetMapping("/{workspaceId}/members/{userId}/unpaid-pay")
    @Operation(summary = "Payroll period (plan §5, H2): before Remove member — the member's work not paid yet (Completed tasks of "
            + "OPEN periods, unpaid snapshots of LOCKED/CLOSED periods, Completed tasks without a period). ADMIN+; 1117 if not a member")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.tenant.dto.response.MemberUnpaidPayResponse>> memberUnpaidPay(
            @PathVariable String workspaceId,
            @PathVariable String userId,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        return ResponseEntity.ok(ApiResponse.success(workspaceService.memberUnpaidPay(callerId, workspaceId, userId)));
    }

    @PostMapping("/{workspaceId}/leave")
    @Operation(summary = "D4: Tự rời khỏi Workspace, chặn nếu caller là OWNER duy nhất còn lại")
    public ResponseEntity<ApiResponse<Void>> leaveWorkspace(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        workspaceService.leaveWorkspace(callerId, workspaceId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/{workspaceId}/marketplace")
    @Operation(summary = "F05 B1: Trạng thái phiên chợ (marketplaceOpen) — bất kỳ thành viên nào cũng xem được")
    public ResponseEntity<ApiResponse<MarketplaceStatusResponse>> getMarketplaceStatus(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        MarketplaceStatusResponse response = workspaceService.getMarketplaceStatus(userId, workspaceId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PatchMapping("/{workspaceId}/marketplace")
    @Operation(summary = "F05 B2: Đóng/mở phiên chợ (ADMIN+), nhận giá trị đích tường minh {open}")
    public ResponseEntity<ApiResponse<MarketplaceStatusResponse>> toggleMarketplace(
            @PathVariable String workspaceId,
            @Valid @RequestBody ToggleMarketplaceRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        MarketplaceStatusResponse response = workspaceService.toggleMarketplace(userId, workspaceId, request.getOpen());
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
