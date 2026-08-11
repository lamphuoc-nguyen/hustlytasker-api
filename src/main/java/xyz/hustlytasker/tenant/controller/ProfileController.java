package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.dto.request.CreateProfileRequest;
import xyz.hustlytasker.tenant.dto.request.CreateWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.request.SelectProfileRequest;
import xyz.hustlytasker.tenant.dto.response.ProfileResponse;
import xyz.hustlytasker.tenant.dto.response.SelectProfileResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;
import xyz.hustlytasker.tenant.service.ProfileService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/profiles")
@RequiredArgsConstructor
@Tag(name = "Profile API", description = "Quản lý Profile (tổ chức/team) và Workspace trực thuộc")
public class ProfileController {

    private final ProfileService profileService;
    private final CookieUtil cookieUtil;
    private final JwtUtil jwtUtil;

    @PostMapping
    @Operation(summary = "Tạo Profile mới cho user hiện tại, tự động gán quyền OWNER")
    public ResponseEntity<ApiResponse<ProfileResponse>> createProfile(
            @Valid @RequestBody CreateProfileRequest request,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        ProfileResponse response = profileService.createProfile(userDetails.getId(), request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/me")
    @Operation(summary = "Liệt kê tất cả Profile mà user hiện tại có quyền truy cập, kèm role")
    public ResponseEntity<ApiResponse<List<ProfileResponse>>> getMyProfiles(
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        List<ProfileResponse> response = profileService.getMyProfiles(userDetails.getId());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/select")
    @Operation(summary = "Chuyển Profile đang active — re-sign access token với claim activeProfileId mới")
    public ResponseEntity<ApiResponse<SelectProfileResponse>> selectProfile(
            @Valid @RequestBody SelectProfileRequest request,
            @AuthenticationPrincipal CustomUserDetails userDetails,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
        SelectProfileResponse response = profileService.selectProfile(
                userDetails.getId(),
                userDetails.getUser().getRole().name(),
                userDetails.getSessionVersion(),
                request.getProfileId());

        // Web client (cookie-based): re-set cookie ngay để các request tiếp theo dùng token mới.
        // Mobile/API client (Bearer): đọc accessToken mới từ body response.
        boolean isWebClient = cookieUtil.getCookieValue(httpRequest, CookieUtil.ACCESS_TOKEN_COOKIE).isPresent();
        if (isWebClient) {
            cookieUtil.setAccessTokenCookie(httpResponse, response.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), httpRequest.isSecure());
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{profileId}/workspaces")
    @Operation(summary = "Liệt kê Workspace đang ACTIVE của 1 Profile mà user có quyền xem")
    public ResponseEntity<ApiResponse<List<WorkspaceResponse>>> getProfileWorkspaces(
            @PathVariable String profileId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        List<WorkspaceResponse> response = profileService.getProfileWorkspaces(userDetails.getId(), profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{profileId}/workspaces")
    @Operation(summary = "Tạo Workspace mới trong Profile (yêu cầu role OWNER/ADMIN của Profile), tự động gán quyền OWNER cho người tạo")
    public ResponseEntity<ApiResponse<WorkspaceResponse>> createWorkspace(
            @PathVariable String profileId,
            @Valid @RequestBody CreateWorkspaceRequest request,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        WorkspaceResponse response = profileService.createWorkspace(userDetails.getId(), profileId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{profileId}/workspaces/trash")
    @Operation(summary = "Liệt kê Workspace đã xoá mềm (SOFT_DELETED) của Profile — chỉ OWNER của Profile xem được")
    public ResponseEntity<ApiResponse<List<WorkspaceResponse>>> getWorkspaceTrash(
            @PathVariable String profileId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        List<WorkspaceResponse> response = profileService.getWorkspaceTrash(userDetails.getId(), profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
