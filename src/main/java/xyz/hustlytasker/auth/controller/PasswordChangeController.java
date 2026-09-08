package xyz.hustlytasker.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.dto.request.ChangePasswordRequest;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.user.entity.User;

/**
 * P8 Giai đoạn C — {@code POST /api/v1/users/me/password}.
 *
 * <h2>Vì sao đường dẫn nói "users" mà class lại nằm trong module {@code auth}</h2>
 * Đường dẫn là của checklist C1, đặt cạnh {@code PATCH /api/v1/users/me} của Giai đoạn B để cả hai
 * cùng nằm trên bề mặt "hồ sơ của chính tôi" mà người dùng thấy. Nhưng <b>code thì không được nằm
 * trong module {@code user}</b>: {@code auth} đã khai {@code user::entity} / {@code user::service} /
 * {@code user::dto-response}, nên một cạnh {@code user -> auth} sẽ ĐÓNG VÒNG và {@code ModulithTest}
 * đỏ ngay — cùng hình dạng đã buộc Giai đoạn B phải dựng {@code UserAuditPort}.
 *
 * <p>Và đây là việc của {@code auth} thật, không phải chỉ vì ràng buộc kỹ thuật: nó đụng
 * {@code passwordEncoder}, chính sách mật khẩu, bảng {@code Session}, {@code sessionVersion} và việc
 * cấp lại token — toàn bộ đều là tài sản của {@code auth}. <b>Đường dẫn thuộc về người dùng, code
 * thuộc về module sở hữu dữ liệu.</b> Hai thứ đó không bắt buộc phải trùng tên.
 *
 * <h2>Vì sao là controller riêng chứ không thêm vào {@link WebAuthController}</h2>
 * {@code WebAuthController} gắn cứng {@code @RequestMapping("/api/auth")}; một method trong đó không
 * thể phục vụ {@code /api/v1/users/...}. Tách class là cách duy nhất giữ đúng đường dẫn C1.
 *
 * <h2>⚠️ Chỉ có bản WEB — cố ý, và đây là giới hạn cần biết</h2>
 * Cùng tiền lệ mọi luồng mật khẩu khác: {@code forgot-password}, {@code verify-otp},
 * {@code reset-password} đều CHỈ có trên {@code WebAuthController}; {@code MobileAuthController} chỉ
 * có {@code login}/{@code refresh}/{@code logout}. Endpoint này trả credential mới <b>qua cookie</b>,
 * không qua thân response — giữ đúng nguyên tắc của {@code /api/auth/login} (token không bao giờ
 * xuất hiện trong body ở luồng web, để XSS không đọc được).
 *
 * <p>Hệ quả cho client mobile: nếu một client Bearer-token gọi endpoint này, nó sẽ đổi được mật khẩu
 * nhưng <b>mất phiên</b> — access token cũ chết ngay (bump {@code sessionVersion}), refresh token cũ
 * bị thu hồi, và token mới chỉ nằm trong cookie mà nó không dùng. Nó phải đăng nhập lại. Đó là hành
 * vi ĐÚNG với bề mặt sản phẩm hiện tại (mobile cũng chưa đặt lại mật khẩu được), <b>không</b> phải
 * một lỗ hổng — nhưng khi P-nào-đó mở bề mặt mobile cho mật khẩu thì phải làm cả hai đầu cùng lượt.
 */
@RestController
@RequestMapping("/api/v1/users/me/password")
@RequiredArgsConstructor
@Tag(name = "User API", description = "Các API quản lý thông tin người dùng")
public class PasswordChangeController {

    private final AuthService authService;
    private final CookieUtil cookieUtil;
    private final JwtUtil jwtUtil;

    @PostMapping
    @Operation(
            summary = "Đổi mật khẩu của chính mình",
            description = """
                    P8 · changePassword. Yêu cầu mật khẩu hiện tại; chỉ đổi được mật khẩu của CHÍNH
                    người đang đăng nhập (thân request không có trường định danh người dùng nào).

                    Sau khi đổi thành công, MỌI phiên khác của tài khoản bị thu hồi — cả access token
                    lẫn refresh token — và cookie của chính người gọi được cấp lại ngay trong response
                    này, nên họ không bị đăng xuất. Access token dùng để gọi chính request này sẽ
                    KHÔNG còn hợp lệ ở request kế tiếp.

                    Tài khoản đăng nhập bằng Google chưa từng đặt mật khẩu sẽ bị từ chối kèm hướng dẫn
                    dùng luồng "Quên mật khẩu" để đặt lần đầu.""")
    public ResponseEntity<ApiResponse<Void>> changePassword(
            // H22: bind cả `CustomUserDetails` thay vì chỉ `expression = "user"` — claim
            // `impersonatorId` nằm ở lớp UserDetails, không nằm trên entity `User`.
            @AuthenticationPrincipal CustomUserDetails userDetails,
            @Valid @RequestBody ChangePasswordRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
        User user = userDetails.getUser();
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        String userAgent = httpRequest.getHeader("User-Agent");

        // `user.getId()` từ SecurityContext — KHÔNG có userId nào đến từ thân request (D3 / msg#4).
        AuthResponse authResponse = authService.changePassword(
                user.getId(), userDetails.getImpersonatorId(), request, ClientType.WEB, ipAddress, userAgent);

        // msg#24 "cấp lại cookie" — cùng đúng hai dòng mà /api/auth/login và /api/auth/refresh dùng.
        boolean isSecure = httpRequest.isSecure();
        cookieUtil.setAccessTokenCookie(httpResponse, authResponse.getAccessToken(),
                jwtUtil.getAccessTokenExpirationMs(), isSecure);
        cookieUtil.setRefreshTokenCookie(httpResponse, authResponse.getRefreshToken(),
                jwtUtil.getRefreshTokenExpirationMs(), isSecure);

        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Đổi mật khẩu thành công")
                .build());
    }
}
