package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.dto.response.LandingResponse;
import xyz.hustlytasker.tenant.dto.response.RolloverResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.service.WorkspaceService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/workspaces")
@RequiredArgsConstructor
@Tag(name = "Workspace API", description = "Quản lý Workspace và điều hướng landing page")
public class WorkspaceController {

    private final WorkspaceService workspaceService;

    @GetMapping("/landing")
    @Operation(summary = "Xác định Workspace landing của user trong 1 Profile (theo role cao nhất)")
    public ResponseEntity<ApiResponse<LandingResponse>> getLanding(
            @RequestParam String profileId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        LandingResponse response = workspaceService.getLanding(userDetails.getId(), profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{workspaceId}/members")
    @Operation(summary = "Liệt kê thành viên Workspace (yêu cầu là thành viên)")
    public ResponseEntity<ApiResponse<List<WorkspaceMemberResponse>>> getMembers(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        List<WorkspaceMemberResponse> response = workspaceService.getMembers(userDetails.getId(), workspaceId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @DeleteMapping("/{workspaceId}")
    @Operation(summary = "Xoá mềm Workspace (chỉ OWNER), khôi phục được trong 30 ngày")
    public ResponseEntity<ApiResponse<Void>> deleteWorkspace(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        workspaceService.deleteWorkspace(userDetails.getId(), workspaceId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{workspaceId}/restore")
    @Operation(summary = "Khôi phục Workspace đã xoá mềm (chỉ OWNER, trong cửa sổ 30 ngày)")
    public ResponseEntity<ApiResponse<Void>> restoreWorkspace(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        workspaceService.restoreWorkspace(userDetails.getId(), workspaceId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{workspaceId}/rollover")
    @Operation(summary = "Tạo Workspace tháng kế tiếp từ Workspace nguồn (tên dạng 'Tháng M/YYYY'), yêu cầu tối thiểu ADMIN. " +
            "Copy Task chưa hoàn tất phụ thuộc F04, hiện tasksCopied luôn = 0.")
    public ResponseEntity<ApiResponse<RolloverResponse>> rollover(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        RolloverResponse response = workspaceService.rollover(userDetails.getId(), workspaceId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
