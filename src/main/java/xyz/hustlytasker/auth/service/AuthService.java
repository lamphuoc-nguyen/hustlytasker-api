package xyz.hustlytasker.auth.service;

import xyz.hustlytasker.auth.dto.request.*;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.dto.response.VerifyOtpResponse;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.user.entity.User;

public interface AuthService {

    /**
     * AF E2 — lõi phát OTP đặt lại mật khẩu dùng chung cho {@link #forgotPassword} và quản trị user hệ thống. {@code email} đã
     * chuẩn hoá (hạ chữ thường + trim) — {@code verifyOtp} tra theo đúng dạng đó. Không kiểm trần, không kiểm tồn tại: caller lo.
     */
    void issuePasswordResetOtp(User user, String email, String ipAddress);

    AuthResponse login(LoginRequest request, ClientType clientType, String ipAddress, String userAgent);

    AuthResponse loginWithOAuth2(String userId, ClientType clientType, String ipAddress, String userAgent);

    AuthResponse refresh(String refreshToken, ClientType clientType, String ipAddress, String userAgent);

    void logout(String refreshToken, String userId);

    void logoutAllDevices(String userId);

    void signup(SignupRequest request, String ipAddress, String baseUrl);

    void verifyEmail(String token);

    void forgotPassword(ForgotPasswordRequest request, String ipAddress);

    VerifyOtpResponse verifyOtp(VerifyOtpRequest request);

    void resetPassword(ResetPasswordRequest request);

    AuthResponse impersonate(String targetUserId, String impersonatorId, String ipAddress);

    /**
     * P5 MỤC 5 (2026-09-08) — {@code rawImpersonationRefreshToken} là refresh token cookie của phiên
     * đóng vai ĐANG được thoát ra (caller đọc từ request, không phải từ SecurityContext), dùng để thu
     * hồi đúng session đó trước khi cấp token mới cho admin. Xem javadoc {@code AuthServiceImpl}.
     */
    AuthResponse revertImpersonation(String impersonatorId, String rawImpersonationRefreshToken, String ipAddress);

    /**
     * P8 Giai đoạn C — người đang đăng nhập tự đổi mật khẩu của CHÍNH mình.
     *
     * <p>⚠️ Phân biệt với {@link #resetPassword}: cái kia là luồng CÔNG KHAI (quên mật khẩu → OTP qua
     * email → exchange token), người gọi chưa đăng nhập và chứng minh quyền sở hữu bằng email. Cái
     * này đòi người gọi đã đăng nhập và chứng minh bằng <b>mật khẩu hiện tại</b>. Hai luồng dùng chung
     * phần lõi (đặt hash mới, bump {@code sessionVersion}, thu hồi session) nhưng khác nhau ở đầu vào
     * lẫn ở kết cục: {@code resetPassword} để người dùng đăng nhập lại, còn hàm này <b>cấp lại
     * credential ngay</b> để chính người vừa đổi không bị đá ra.
     *
     * @param callerUserId từ {@code SecurityContext}, KHÔNG từ thân request (D3 / msg#4 — xem javadoc
     *                     {@code ChangePasswordRequest} cho hai lỗ mà hệ cũ đã trả giá ở đúng chỗ này).
     * @param impersonatorId claim {@code impersonatorId} trong JWT của người gọi, {@code null} nếu
     *                     đây là phiên đăng nhập bình thường. Khác {@code null} ⇒ từ chối với
     *                     {@code IMPERSONATE_ACTION_BLOCKED} (OPEN_ITEMS H22 / P8 msg#17): một admin
     *                     đang đóng vai KHÔNG được đổi mật khẩu của người bị đóng vai, vì thao tác
     *                     này bump {@code sessionVersion} và đá nạn nhân khỏi mọi thiết bị.
     *                     Truyền tường minh chứ không đọc {@code SecurityContextHolder} trong service.
     * @param clientType   quyết định session mới thuộc loại nào; caller web truyền {@code WEB}.
     * @return {@code AuthResponse} chứa access + refresh token MỚI. Bắt buộc phải trả, không được
     *         {@code void}: lượt đổi mật khẩu vừa bump {@code sessionVersion} nên access token mà
     *         người gọi vừa dùng để gọi API này <b>đã chết ngay khi hàm trả về</b>.
     */
    AuthResponse changePassword(String callerUserId, String impersonatorId,
                                ChangePasswordRequest request,
                                ClientType clientType, String ipAddress, String userAgent);
}