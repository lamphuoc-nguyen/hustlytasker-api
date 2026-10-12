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

    /**
     * QA VQ-08 — ends the caller's sign-in on THIS device: the one the refresh token belongs to and, when the caller's access
     * token names one ({@code accessSessionId} = its {@code sid} claim), that one too (only ever one of {@code userId}'s own).
     * Every access token of an ended sign-in is refused at once. Other devices stay signed in — {@link #logoutAllDevices} ends them.
     */
    void logout(String refreshToken, String userId, String accessSessionId);

    /** A caller that has no access token at hand (or one minted before QA VQ-08). */
    default void logout(String refreshToken, String userId) {
        logout(refreshToken, userId, null);
    }

    /**
     * Ends every sign-in of {@code userId} (and every impersonation {@code userId} started, as an admin). {@code impersonatorId}
     * is the caller's JWT claim: non-null means an admin is acting as {@code userId}, and the call is refused with
     * {@code IMPERSONATE_ACTION_BLOCKED} (1252) before any write — it would sign the victim out of every real device (r3-final).
     */
    void logoutAllDevices(String userId, String impersonatorId);

    void signup(SignupRequest request, String ipAddress, String baseUrl);

    void verifyEmail(String token);

    void forgotPassword(ForgotPasswordRequest request, String ipAddress);

    VerifyOtpResponse verifyOtp(VerifyOtpRequest request);

    void resetPassword(ResetPasswordRequest request);

    /**
     * QA VQ-09 — {@code impersonatorSessionId} is the {@code sid} of the admin's own access token: the impersonation session
     * inherits that sign-in's real login time and never ends later than it (nor later than its own 7 days).
     */
    AuthResponse impersonate(String targetUserId, String impersonatorId, String ipAddress, String impersonatorSessionId);

    default AuthResponse impersonate(String targetUserId, String impersonatorId, String ipAddress) {
        return impersonate(targetUserId, impersonatorId, ipAddress, null);
    }

    /**
     * P5 MỤC 5 (2026-09-08) — {@code rawImpersonationRefreshToken} là refresh token cookie của phiên
     * đóng vai ĐANG được thoát ra (caller đọc từ request, không phải từ SecurityContext), dùng để thu
     * hồi đúng session đó trước khi cấp token mới cho admin. Xem javadoc {@code AuthServiceImpl}.
     *
     * <p>QA VQ-08/VQ-09 — {@code impersonationSessionId} is the {@code sid} of the impersonation access token: that sign-in is
     * ended too (so a copied impersonation token dies with the revert), and the admin's new session keeps the admin's real
     * login time, so impersonate + revert never resets the absolute cap.
     */
    AuthResponse revertImpersonation(String impersonatorId, String rawImpersonationRefreshToken, String ipAddress,
                                     String impersonationSessionId);

    default AuthResponse revertImpersonation(String impersonatorId, String rawImpersonationRefreshToken, String ipAddress) {
        return revertImpersonation(impersonatorId, rawImpersonationRefreshToken, ipAddress, null);
    }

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