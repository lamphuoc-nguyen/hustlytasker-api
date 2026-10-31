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
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.dto.request.ChangeProfileMemberRoleRequest;
import xyz.hustlytasker.tenant.dto.request.CreateProfileRequest;
import xyz.hustlytasker.tenant.dto.request.CreateWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.request.InviteToAgencyRequest;
import xyz.hustlytasker.tenant.dto.request.InviteToWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.request.SelectProfileRequest;
import xyz.hustlytasker.tenant.dto.request.TransferProfileOwnershipRequest;
import xyz.hustlytasker.tenant.dto.request.UpdateProfileSettingsRequest;
import xyz.hustlytasker.tenant.dto.response.ProfileSettingsResponse;
import xyz.hustlytasker.tenant.dto.response.InviteToAgencyResponse;
import xyz.hustlytasker.tenant.dto.response.InviteToWorkspaceResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileAccessRequestResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileMemberResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileOwnershipTransferResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileTrashResponse;
import xyz.hustlytasker.tenant.dto.response.SelectProfileResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.service.CrossTeamAccessService;
import xyz.hustlytasker.tenant.service.ProfileMembershipService;
import xyz.hustlytasker.tenant.service.ProfileInvitationService;
import xyz.hustlytasker.tenant.service.ProfileService;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/profiles")
@RequiredArgsConstructor
@Tag(name = "Profile API", description = "Quản lý Profile (tổ chức/team) và Workspace trực thuộc")
public class ProfileController {

    private final ProfileService profileService;
    private final WorkspaceInvitationService workspaceInvitationService;
    private final ProfileInvitationService profileInvitationService;
    private final CrossTeamAccessService crossTeamAccessService;
    private final ProfileMembershipService profileMembershipService;
    private final CookieUtil cookieUtil;
    private final JwtUtil jwtUtil;

    @PostMapping
    @Operation(summary = "Tạo Profile mới cho user hiện tại, tự động gán quyền OWNER")
    public ResponseEntity<ApiResponse<ProfileResponse>> createProfile(
            @Valid @RequestBody CreateProfileRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        ProfileResponse response = profileService.createProfile(userId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/me")
    @Operation(summary = "Liệt kê tất cả Profile mà user hiện tại có quyền truy cập, kèm role")
    public ResponseEntity<ApiResponse<List<ProfileResponse>>> getMyProfiles(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<ProfileResponse> response = profileService.getMyProfiles(userId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/select")
    @Operation(summary = "Chuyển Profile đang active — re-sign access token với claim activeProfileId mới")
    public ResponseEntity<ApiResponse<SelectProfileResponse>> selectProfile(
            @Valid @RequestBody SelectProfileRequest request,
            @AuthenticationPrincipal(expression = "id") String userId,
            @AuthenticationPrincipal(expression = "user.role.name()") String role,
            @AuthenticationPrincipal(expression = "sessionVersion") Integer sessionVersion,
            @AuthenticationPrincipal(expression = "sessionId") String sessionId,
            @AuthenticationPrincipal(expression = "impersonatorId") String impersonatorId,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
        SelectProfileResponse response = profileService.selectProfile(
                userId,
                role,
                sessionVersion,
                request.getProfileId(),
                sessionId,
                impersonatorId);

        // Web client (cookie-based): re-set cookie ngay để các request tiếp theo dùng token mới.
        // Mobile/API client (Bearer): đọc accessToken mới từ body response.
        boolean isWebClient = cookieUtil.getCookieValue(httpRequest, CookieUtil.ACCESS_TOKEN_COOKIE).isPresent();
        if (isWebClient) {
            cookieUtil.setAccessTokenCookie(httpResponse, response.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), httpRequest.isSecure());
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // ── P6 Giai đoạn C · thùng rác Profile ────────────────────────────────────────────────────────
    //
    // ⚠️ THỨ TỰ KHAI BÁO Ở ĐÂY KHÔNG PHẢI TÌNH CỜ: `/trash` là một segment tĩnh và phải đứng trước mọi
    // route `/{profileId}/...`. Spring ưu tiên pattern tĩnh hơn pattern có biến nên nó vẫn đúng nếu đảo,
    // nhưng để cạnh nhau thì người sau đọc một lần là thấy — và không ai vô tình thêm
    // `GET /{profileId}` nuốt mất nó.

    @GetMapping("/trash")
    @Operation(summary = "C6: Thùng rác Profile — mọi Profile SOFT_DELETED mà user hiện tại là OWNER, kèm hạn khôi phục")
    public ResponseEntity<ApiResponse<List<ProfileTrashResponse>>> getMyTrashedProfiles(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<ProfileTrashResponse> response = profileService.getMyTrashedProfiles(userId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @DeleteMapping("/{profileId}")
    @Operation(summary = "C2: Xoá mềm Profile (chỉ OWNER) — vào thùng rác 30 ngày, idempotent, KHÔNG xoá theo Workspace/Task nào")
    public ResponseEntity<ApiResponse<Void>> deleteProfile(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        profileService.deleteProfile(userId, profileId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{profileId}/restore")
    @Operation(summary = "C5: Khôi phục Profile từ thùng rác (chỉ OWNER, trong 30 ngày kể từ lúc xoá)")
    public ResponseEntity<ApiResponse<ProfileResponse>> restoreProfile(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        ProfileResponse response = profileService.restoreProfile(userId, profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{profileId}/settings")
    @Operation(summary = "D1: Xem settings của Profile (bất kỳ vai nào có ProfileAccess) — kèm callerRole để client biết có sửa được không")
    public ResponseEntity<ApiResponse<ProfileSettingsResponse>> getProfileSettings(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        ProfileSettingsResponse response = profileService.getProfileSettings(userId, profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PatchMapping("/{profileId}/settings")
    @Operation(
            summary = "D2: Sửa settings của Profile (CHỈ OWNER) — name / bannerUrl / logoUrl / portalAccent",
            description = """
                    Ngữ nghĩa MERGE, không ghi đè: trường KHÔNG có trong JSON sẽ không bị đụng tới,
                    còn trường gửi lên null tường minh thì bị xoá. Khác hẳn PATCH /api/v1/users/me
                    (Giai đoạn B) vốn ghi đè mọi trường mỗi lượt — đừng suy cái này ra cái kia.

                    portalAccent nằm trong cột jsonb `settings` và được merge THEO KHOÁ: mọi khoá
                    khác trong đó được giữ nguyên. Giá trị phải là #RGB hoặc #RRGGBB; gửi giá trị
                    sai định dạng (kể cả chuỗi rỗng) sẽ XOÁ khoá này thay vì báo lỗi — đó là cách
                    "quay về màu mặc định" của hệ cũ, không phải thiếu sót.

                    Thân request rỗng (không trường nào) trả lỗi 1233 chứ không phải 200.""")
    public ResponseEntity<ApiResponse<ProfileSettingsResponse>> updateProfileSettings(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody UpdateProfileSettingsRequest request
    ) {
        ProfileSettingsResponse response = profileService.updateProfileSettings(userId, profileId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping(value = "/{profileId}/banner", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(
            summary = "F1: Đổi ảnh banner của Profile (CHỈ OWNER, multipart)",
            description = """
                    Banner là ảnh CHỮ NHẬT 1500x500 — khác avatar/logo vốn vuông 512x512. Ảnh được
                    xoay theo EXIF, cắt canh giữa cho vừa khung rồi chuyển webp ở phía server.
                    Tối đa 10MB.""")
    public ResponseEntity<ApiResponse<ProfileSettingsResponse>> updateProfileBanner(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                profileService.updateProfileBanner(userId, profileId, file)));
    }

    @PostMapping(value = "/{profileId}/logo", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(
            summary = "F1: Đổi logo của Profile (CHỈ OWNER, multipart)",
            description = "512x512, cắt canh giữa, webp. Tối đa 5MB — trần riêng, thấp hơn avatar/banner.")
    public ResponseEntity<ApiResponse<ProfileSettingsResponse>> updateProfileLogo(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                profileService.updateProfileLogo(userId, profileId, file)));
    }

    @GetMapping("/{profileId}/workspaces")
    @Operation(summary = "Liệt kê Workspace đang ACTIVE của 1 Profile mà user có quyền xem")
    public ResponseEntity<ApiResponse<List<WorkspaceResponse>>> getProfileWorkspaces(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<WorkspaceResponse> response = profileService.getProfileWorkspaces(userId, profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{profileId}/workspaces")
    @Operation(summary = "Tạo Workspace mới trong Profile (yêu cầu role OWNER/ADMIN của Profile), tự động gán quyền OWNER cho người tạo")
    public ResponseEntity<ApiResponse<WorkspaceResponse>> createWorkspace(
            @PathVariable String profileId,
            @Valid @RequestBody CreateWorkspaceRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        WorkspaceResponse response = profileService.createWorkspace(userId, profileId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{profileId}/workspaces/trash")
    @Operation(summary = "Liệt kê Workspace đã xoá mềm (SOFT_DELETED) của Profile — chỉ OWNER của Profile xem được")
    public ResponseEntity<ApiResponse<List<WorkspaceResponse>>> getWorkspaceTrash(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<WorkspaceResponse> response = profileService.getWorkspaceTrash(userId, profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{profileId}/workspaces/{workspaceId}/invitations")
    @Operation(summary = "B1: Mời user vào 1 Workspace cụ thể trong Profile (alias nested-route của POST /workspaces/{workspaceId}/invitations)")
    public ResponseEntity<ApiResponse<InviteToWorkspaceResponse>> inviteToWorkspaceViaProfile(
            @PathVariable String profileId,
            @PathVariable String workspaceId,
            @Valid @RequestBody InviteToWorkspaceRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        InviteToWorkspaceResponse response = workspaceInvitationService.inviteToWorkspaceViaProfile(userId, profileId, workspaceId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{profileId}/workspaces/{workspaceId}/invitations")
    @Operation(summary = "F1: Lịch sử mọi lời mời của 1 Workspace (mọi status, không chỉ PENDING) — ADMIN+, filter theo status optional")
    public ResponseEntity<ApiResponse<List<WorkspaceInvitationResponse>>> getInvitationHistory(
            @PathVariable String profileId,
            @PathVariable String workspaceId,
            @RequestParam(required = false) InvitationStatus status,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        List<WorkspaceInvitationResponse> response = workspaceInvitationService.getInvitationHistory(callerId, profileId, workspaceId, status);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{profileId}/invitations")
    @Operation(summary = "Mời 1 user vào Agency (không kèm Workspace) — OWNER/ADMIN của Profile. Đã trong Agency ⇒ 1637, là CLIENT ⇒ 1115")
    public ResponseEntity<ApiResponse<InviteToAgencyResponse>> inviteToAgency(
            @PathVariable String profileId,
            @Valid @RequestBody InviteToAgencyRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(profileInvitationService.invite(userId, profileId, request)));
    }

    @GetMapping("/{profileId}/invitations")
    @Operation(summary = "Lịch sử lời mời vào Agency (mọi status, filter optional) — OWNER/ADMIN của Profile")
    public ResponseEntity<ApiResponse<List<WorkspaceInvitationResponse>>> getAgencyInvitations(
            @PathVariable String profileId,
            @RequestParam(required = false) InvitationStatus status,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        return ResponseEntity.ok(ApiResponse.success(profileInvitationService.getInvitations(callerId, profileId, status)));
    }

    @PostMapping("/{profileId}/invitations/{invitationId}/revoke")
    @Operation(summary = "Thu hồi lời mời vào Agency — OWNER/ADMIN của Profile, idempotent khi lời mời đã được xử lý")
    public ResponseEntity<ApiResponse<Void>> revokeAgencyInvitation(
            @PathVariable String profileId,
            @PathVariable String invitationId,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        profileInvitationService.revoke(callerId, profileId, invitationId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/{profileId}/members")
    @Operation(summary = "B4: Roster của Profile — mọi user có ProfileAccess trong Profile này, kèm username/displayName/avatarUrl")
    public ResponseEntity<ApiResponse<List<ProfileMemberResponse>>> getProfileMembers(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<ProfileMemberResponse> response = profileService.getProfileMembers(userId, profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PatchMapping("/{profileId}/members/{userId}/role")
    @Operation(summary = "AF D2: Đổi role thành viên Profile (chỉ OWNER) — chỉ giữa ADMIN và USER; OWNER, CLIENT hay chính mình ⇒ 1343. " +
            "Không đổi role trong Workspace")
    public ResponseEntity<ApiResponse<Void>> changeProfileMemberRole(
            @PathVariable String profileId,
            @PathVariable String userId,
            @Valid @RequestBody ChangeProfileMemberRoleRequest request,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        profileMembershipService.changeMemberRole(callerId, profileId, userId, request.getRole());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{profileId}/ownership-transfer")
    @Operation(summary = "AF D3: Chuyển quyền sở hữu Profile (chỉ OWNER) cho một thành viên ADMIN/USER. Cùng một lượt: người gọi xuống " +
            "ADMIN, người nhận thành OWNER, mọi Workspace người gọi đang sở hữu (kể cả thùng rác) đổi chủ theo. Muốn chuyển riêng một " +
            "Workspace thì dùng PATCH /workspaces/{id}/members/{userId}/role hai bước. Xung đột đồng thời ⇒ 1344")
    public ResponseEntity<ApiResponse<ProfileOwnershipTransferResponse>> transferProfileOwnership(
            @PathVariable String profileId,
            @Valid @RequestBody TransferProfileOwnershipRequest request,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        ProfileOwnershipTransferResponse response = profileMembershipService.transferOwnership(callerId, profileId, request.getTargetUserId());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{targetProfileId}/cross-team-requests")
    @Operation(summary = "E1: Xin quyền cross-team vào Profile khác — caller phải đang là OWNER/ADMIN của ít nhất 1 Profile")
    public ResponseEntity<ApiResponse<ProfileAccessRequestResponse>> requestCrossTeamAccess(
            @PathVariable String targetProfileId,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        ProfileAccessRequestResponse response = crossTeamAccessService.requestCrossTeamAccess(callerId, targetProfileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{profileId}/cross-team-requests")
    @Operation(summary = "E5: Danh sách cross-team request đang PENDING nhắm vào Profile này — chỉ OWNER/ADMIN xem được")
    public ResponseEntity<ApiResponse<List<ProfileAccessRequestResponse>>> getPendingCrossTeamRequests(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        List<ProfileAccessRequestResponse> response = crossTeamAccessService.getPendingCrossTeamRequests(callerId, profileId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @DeleteMapping("/{profileId}/cross-team-access/{userId}")
    @Operation(summary = "E4: Thu hồi ProfileAccess đã cấp (hard-delete) — chỉ OWNER/ADMIN của Profile")
    public ResponseEntity<ApiResponse<Void>> removeCrossTeamAccess(
            @PathVariable String profileId,
            @PathVariable String userId,
            @AuthenticationPrincipal(expression = "id") String callerId
    ) {
        crossTeamAccessService.removeCrossTeamAccess(callerId, profileId, userId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
