package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.access.dto.request.SetDelegationRequest;
import xyz.hustlytasker.tenant.access.dto.request.SetManagedProjectsRequest;
import xyz.hustlytasker.tenant.access.dto.request.SetMemberAccessRequest;
import xyz.hustlytasker.tenant.access.dto.response.MemberAccessResponse;
import xyz.hustlytasker.tenant.access.dto.response.MyAccessResponse;
import xyz.hustlytasker.tenant.access.service.MemberAccessAdminService;

import java.util.List;

/**
 * Video review 2026-10-14, round R0 (SPEC.md §3.1): per-person access — the Workload / Calendar / Analytics views, money and
 * the D1 edits — the Supervisors' managed projects and the Owner → Supervisor delegation. Guards live in the service.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Member Access API", description = "Velox — quyền xem/sửa từng người (D1, D6): Owner cấp, Supervisor cấp lại trong giới hạn uỷ quyền")
public class MemberAccessController {

    private static final String BASE = "/api/v1/workspaces/{workspaceId}";

    private final MemberAccessAdminService memberAccessAdminService;

    @GetMapping(BASE + "/me/access")
    @Operation(summary = "Quyền hiệu lực của chính mình trong workspace (MEMBER+) — tính lại mỗi lần gọi")
    public ResponseEntity<ApiResponse<MyAccessResponse>> myAccess(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(memberAccessAdminService.myAccess(userId, workspaceId)));
    }

    @GetMapping(BASE + "/members/access")
    @Operation(summary = "Bảng quyền từng người (OWNER: mọi người; Supervisor có uỷ quyền: chỉ nhóm Editor và các quyền được uỷ)")
    public ResponseEntity<ApiResponse<List<MemberAccessResponse>>> listMembers(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(memberAccessAdminService.listMembers(userId, workspaceId)));
    }

    @PutMapping(BASE + "/members/{targetUserId}/access/{permission}")
    @Operation(summary = "Đặt một quyền cho một người: OWNER ghi ô của Owner (kể cả Tắt), Supervisor ghi ô uỷ quyền trong giới hạn")
    public ResponseEntity<ApiResponse<MemberAccessResponse>> setGrant(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @PathVariable String permission,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody SetMemberAccessRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                memberAccessAdminService.setGrant(userId, workspaceId, targetUserId, permission, request)));
    }

    @DeleteMapping(BASE + "/members/{targetUserId}/access/{permission}")
    @Operation(summary = "OWNER: về mặc định theo vai trò (xoá ô của Owner); Supervisor: xoá dòng mình đã cấp")
    public ResponseEntity<ApiResponse<MemberAccessResponse>> resetGrant(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @PathVariable String permission,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                memberAccessAdminService.resetGrant(userId, workspaceId, targetUserId, permission)));
    }

    @PutMapping(BASE + "/members/{targetUserId}/managed-projects")
    @Operation(summary = "OWNER: các project Supervisor quản lý (phạm vi mặc định của ba màn xem; rỗng = chỉ việc của mình)")
    public ResponseEntity<ApiResponse<MemberAccessResponse>> setManagedProjects(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody SetManagedProjectsRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                memberAccessAdminService.setManagedProjects(userId, workspaceId, targetUserId, request)));
    }

    @PutMapping(BASE + "/members/{targetUserId}/delegation")
    @Operation(summary = "OWNER: uỷ quyền cho Supervisor cấp lại — loại quyền, nhóm Editor, phạm vi tối đa")
    public ResponseEntity<ApiResponse<MemberAccessResponse>> setDelegation(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody SetDelegationRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                memberAccessAdminService.setDelegation(userId, workspaceId, targetUserId, request)));
    }

    @DeleteMapping(BASE + "/members/{targetUserId}/delegation")
    @Operation(summary = "OWNER: thu hồi uỷ quyền — các quyền Supervisor đã cấp qua nó hết hiệu lực, quyền Owner cấp trực tiếp giữ nguyên")
    public ResponseEntity<ApiResponse<MemberAccessResponse>> revokeDelegation(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                memberAccessAdminService.revokeDelegation(userId, workspaceId, targetUserId)));
    }
}
