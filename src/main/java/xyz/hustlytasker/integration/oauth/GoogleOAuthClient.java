package xyz.hustlytasker.integration.oauth;

import java.time.LocalDateTime;

/**
 * Cổng cho ba lệnh gọi OAuth thật của Google mà luồng "kết nối Google Drive" cần — TÁI SỬ DỤNG
 * {@code GOOGLE_CLIENT_ID}/{@code GOOGLE_CLIENT_SECRET} đã có sẵn cho luồng đăng nhập
 * ({@link xyz.hustlytasker.auth.oauth2.GoogleOAuth2ClientConfig}), nhưng đây là một luồng KHÁC:
 * xin quyền đọc Drive cho một tài khoản ĐÃ đăng nhập, không phải xác thực danh tính.
 *
 * <p>Cố ý không dùng {@code oauth2Login}/{@code ClientRegistrationRepository} của Spring Security
 * cho luồng này — cơ chế đó gắn với {@code SecurityContext}/phiên đăng nhập, còn đây là một hành
 * động nghiệp vụ (nối một tích hợp) của một người dùng đã có phiên từ trước.
 */
public interface GoogleOAuthClient {

    record TokenResult(String accessToken, String refreshToken, LocalDateTime expiresAt, String accountEmail) {}

    /**
     * @param state chuỗi {@code state} đã ký bởi {@link OAuthStateSigner} — gắn thẳng vào URL,
     *              không xử lý gì thêm ở tầng này.
     * @return URL đầy đủ để redirect trình duyệt tới màn hình đồng ý của Google.
     */
    String buildAuthorizationUrl(String state);

    /** Đổi {@code code} (authorization code, dùng một lần) lấy access + refresh token. */
    TokenResult exchangeCode(String code);

    /** Làm mới access token bằng {@code refreshToken} còn hiệu lực. */
    TokenResult refresh(String refreshToken);

    /**
     * Thu hồi một token phía Google (nên ưu tiên {@code refreshToken} — thu hồi nó kéo theo mọi
     * access token đã cấp từ nó). Không ném khi Google trả lỗi — gọi nơi này chỉ nên LOG, không
     * chặn việc xoá hàng cục bộ (xem {@code IntegrationServiceImpl.revokeIntegrationToken}).
     */
    void revoke(String token);
}
