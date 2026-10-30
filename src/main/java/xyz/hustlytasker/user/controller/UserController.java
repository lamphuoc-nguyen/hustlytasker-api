package xyz.hustlytasker.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.user.dto.request.SaveDashboardLayoutRequest;
import xyz.hustlytasker.user.dto.request.UpdateMyProfileRequest;
import xyz.hustlytasker.user.dto.response.DashboardLayoutResponse;
import xyz.hustlytasker.user.dto.response.UserPublicResponse;
import xyz.hustlytasker.user.dto.response.UserResponse;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.dto.request.SaveUserPreferencesRequest;
import xyz.hustlytasker.user.dto.response.UserPreferencesResponse;
import xyz.hustlytasker.user.service.DashboardLayoutService;
import xyz.hustlytasker.user.service.UserPreferencesService;
import xyz.hustlytasker.user.service.UserService;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@Tag(name = "User API", description = "Các API quản lý thông tin người dùng")
public class UserController {

    private final UserService userService;
    private final DashboardLayoutService dashboardLayoutService;
    private final UserPreferencesService userPreferencesService;

    @GetMapping("/me")
    @Operation(summary = "Lấy thông tin đầy đủ của chính user đang đăng nhập")
    public ResponseEntity<ApiResponse<UserResponse>> getCurrentUser(
            @AuthenticationPrincipal(expression = "user") User user,
            // Read by expression, not by importing CustomUserDetails — the user module doesn't depend on auth.
            @AuthenticationPrincipal(expression = "impersonatorId") String impersonatorId) {
        UserResponse responseData = UserResponse.fromEntity(user);
        // Only an impersonation token carries the claim.
        if (impersonatorId != null) {
            userService.findById(impersonatorId).ifPresent(admin -> responseData.setImpersonator(
                    UserResponse.ImpersonatorInfo.builder()
                            .id(admin.getId())
                            .username(admin.getUsername())
                            .displayName(admin.getDisplayName())
                            .build()));
        }
        return ResponseEntity.ok(ApiResponse.success(responseData));
    }

    @PatchMapping("/me")
    @Operation(
            summary = "Cập nhật hồ sơ cá nhân của chính mình (nickname, số điện thoại)",
            description = """
                    P8 · updateProfile. Chỉ sửa được hồ sơ của CHÍNH người đang đăng nhập — thân
                    request không có trường định danh người dùng nào, nên không có tham số để trỏ
                    sang tài khoản khác (chống IDOR, msg#4 của sequence diagram).

                    Ngữ nghĩa GHI ĐÈ, không phải merge: trường gửi thiếu hoặc gửi chuỗi rỗng sẽ XOÁ
                    giá trị đang có — giữ đúng hành vi hệ cũ. Email và username KHÔNG sửa được ở
                    đây; đổi email phải đi luồng xác thực OTP riêng. Thông tin ngân hàng
                    (paymentBankName / paymentAccountNum) chỉ ĐỌC được qua GET /me và được ghi cùng
                    lượt tải ảnh QR, không phải ở endpoint này.

                    V108 (deadline time zones): timeZone (IANA id, e.g. "Europe/London") is MERGED —
                    absent/null keeps it, "" clears it (back to Asia/Ho_Chi_Minh), an unknown id is 400.
                    A body naming neither nickname nor phoneNumber (e.g. {"timeZone": "..."}, the web's
                    automatic zone sync) leaves both untouched.""")
    public ResponseEntity<ApiResponse<UserResponse>> updateCurrentUser(
            @AuthenticationPrincipal(expression = "user") User user,
            // OC B1: claim của phiên đóng vai — null ở phiên thường. Service chặn 1252 khi có.
            @AuthenticationPrincipal(expression = "impersonatorId") String impersonatorId,
            @Valid @RequestBody UpdateMyProfileRequest request) {
        // `user.getId()` lấy từ SecurityContext (JwtAuthenticationFilter đã load từ DB và đã kiểm
        // khoá tài khoản + sessionVersion). KHÔNG có userId nào đến từ thân request — D3.
        User updated = userService.updateMyProfile(user.getId(), impersonatorId, request);
        return ResponseEntity.ok(ApiResponse.success(UserResponse.fromEntity(updated)));
    }

    @PostMapping(value = "/me/avatar", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(
            summary = "F1: Đổi ảnh đại diện của chính mình (multipart)",
            description = """
                    Ảnh được xoay theo EXIF, cắt vuông canh giữa về 512x512 và chuyển sang webp ở
                    phía server, rồi đẩy lên kho ảnh công khai. Trả về hồ sơ đã cập nhật.

                    Tối đa 10MB. Định dạng nhận: JPG/PNG/WebP/HEIC/AVIF. Ảnh có số điểm ảnh quá lớn
                    bị từ chối trước khi giải nén (chống bom giải nén).""")
    public ResponseEntity<ApiResponse<UserResponse>> updateAvatar(
            @AuthenticationPrincipal(expression = "user") User user,
            @AuthenticationPrincipal(expression = "impersonatorId") String impersonatorId,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file
    ) {
        User updated = userService.updateAvatar(user.getId(), impersonatorId, file);
        return ResponseEntity.ok(ApiResponse.success(UserResponse.fromEntity(updated)));
    }

    @PostMapping(value = "/me/payment-qr", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(
            summary = "F1: Đổi ảnh QR nhận tiền + tên ngân hàng + số tài khoản (multipart, ghi CÙNG lượt)",
            description = """
                    Ba giá trị này đi chung MỘT lượt ghi có chủ đích: hệ cũ chỉ có đúng một đường ghi
                    cho cả ba, và người dùng nhập chúng trong cùng một form. Tách ra sẽ tạo được
                    trạng thái mà ảnh QR và số tài khoản hiển thị không khớp nhau — trên đúng màn
                    hình để người khác chuyển tiền vào.

                    Ảnh QR dùng tham số RIÊNG so với avatar: tối đa 4MB, thu vừa 800x800 (không phóng
                    to, không cắt) và nén lossless — một mã QR bị cắt hoặc mất nét là mã không quét
                    được.""")
    public ResponseEntity<ApiResponse<UserResponse>> updatePaymentQr(
            @AuthenticationPrincipal(expression = "user") User user,
            @AuthenticationPrincipal(expression = "impersonatorId") String impersonatorId,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestParam(value = "bankName", required = false) String bankName,
            @RequestParam(value = "accountNum", required = false) String accountNum
    ) {
        User updated = userService.updatePaymentQr(user.getId(), impersonatorId, file, bankName, accountNum);
        return ResponseEntity.ok(ApiResponse.success(UserResponse.fromEntity(updated)));
    }

    @GetMapping("/me/preferences")
    @Operation(summary = "VX-R02 — tuỳ chọn giao diện của chính mình (chưa lưu thì defaultProjectView = null)")
    public ResponseEntity<ApiResponse<UserPreferencesResponse>> getMyPreferences(
            @AuthenticationPrincipal(expression = "user") User user) {
        return ResponseEntity.ok(ApiResponse.success(userPreferencesService.getMyPreferences(user.getId())));
    }

    @PutMapping("/me/preferences")
    @Operation(summary = "VX-R02 — lưu tuỳ chọn giao diện của chính mình; null = quay về mặc định của trang")
    public ResponseEntity<ApiResponse<UserPreferencesResponse>> saveMyPreferences(
            @AuthenticationPrincipal(expression = "user") User user,
            @Valid @RequestBody SaveUserPreferencesRequest request) {
        return ResponseEntity.ok(ApiResponse.success(userPreferencesService.saveMyPreferences(user.getId(), request)));
    }

    @GetMapping("/me/dashboard-layout")
    @Operation(summary = "Bố cục panel widget trang Dashboard của chính mình (chưa từng lưu thì widgets = null, không 404)")
    public ResponseEntity<ApiResponse<DashboardLayoutResponse>> getMyDashboardLayout(
            @AuthenticationPrincipal(expression = "user") User user) {
        return ResponseEntity.ok(ApiResponse.success(dashboardLayoutService.getMyLayout(user.getId())));
    }

    @PutMapping("/me/dashboard-layout")
    @Operation(
            summary = "Lưu bố cục panel widget trang Dashboard của chính mình — ghi đè toàn bộ",
            description = """
                    Gửi trọn trạng thái: id widget đang bật theo thứ tự hiển thị, và cỡ của từng widget.
                    Id widget chỉ kiểm định dạng, không kiểm danh mục. Id trùng bị gộp (giữ lần xuất hiện
                    đầu), cỡ "comfortable" là mặc định nên không được lưu.""")
    public ResponseEntity<ApiResponse<DashboardLayoutResponse>> saveMyDashboardLayout(
            @AuthenticationPrincipal(expression = "user") User user,
            @Valid @RequestBody SaveDashboardLayoutRequest request) {
        return ResponseEntity.ok(ApiResponse.success(dashboardLayoutService.saveMyLayout(user.getId(), request)));
    }

    @GetMapping("/{username}")
    @Operation(summary = "Lấy thông tin công khai của user theo username — chỉ người chung profile đang hoạt động (hoặc chính mình), 30 lượt/phút; ngoài phạm vi trả 404 như username không tồn tại")
    public ResponseEntity<ApiResponse<UserPublicResponse>> getUserByUsername(
            @AuthenticationPrincipal(expression = "user") User caller,
            @PathVariable String username) {
        // Chỉ trả về thông tin công khai (không email/role) — tránh IDOR/enumeration
        // qua endpoint này. Muốn xem đầy đủ thông tin của chính mình thì dùng /me.
        // OC B2: chỉ đồng nghiệp chung profile (hoặc chính mình), trần 30/phút — xem UserService#getUserByUsername.
        User user = userService.getUserByUsername(caller.getId(), username);
        UserPublicResponse responseData = UserPublicResponse.fromEntity(user);
        return ResponseEntity.ok(ApiResponse.success(responseData));
    }
}