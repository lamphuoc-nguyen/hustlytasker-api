package xyz.hustlytasker.integration.oauth;

import java.time.LocalDateTime;

/**
 * Cổng cho ba lệnh gọi OAuth thật của Dropbox — cùng khuôn {@link GoogleOAuthClient}, viết riêng
 * (không tái dùng interface của Google) vì hai lý do: (1) mỗi cổng OAuth trong module này tự sở
 * hữu {@code record TokenResult} của nó, đúng khuôn đã có; (2) chữ ký form/response của Dropbox
 * (host khác nhau cho auth/token/api, tham số {@code token_access_type=offline} thay vì
 * {@code access_type=offline}, revoke xác thực BẰNG chính token cần thu hồi thay vì truyền nó làm
 * query param) đủ khác để một interface dùng chung sẽ phải rò rỉ chi tiết provider ra ngoài chữ ký.
 *
 * <p>Dropbox {@code /oauth2/authorize} và {@code /oauth2/token} sống ở HAI host khác nhau
 * ({@code www.dropbox.com} và {@code api.dropbox.com}), khác Google (cùng dùng
 * {@code accounts.google.com} cho auth, {@code oauth2.googleapis.com} cho token) — xem
 * {@link DropboxOAuthClientImpl} cho cấu hình base URL tương ứng.
 */
public interface DropboxOAuthClient {

    record TokenResult(String accessToken, String refreshToken, LocalDateTime expiresAt, String accountEmail) {}

    /**
     * @param state chuỗi {@code state} đã ký bởi {@link OAuthStateSigner} — gắn thẳng vào URL,
     *              không xử lý gì thêm ở tầng này.
     * @return URL đầy đủ để redirect trình duyệt tới màn hình đồng ý của Dropbox.
     */
    String buildAuthorizationUrl(String state);

    /** Đổi {@code code} (authorization code, dùng một lần) lấy access + refresh token. */
    TokenResult exchangeCode(String code);

    /** Làm mới access token bằng {@code refreshToken} còn hiệu lực. */
    TokenResult refresh(String refreshToken);

    /**
     * Thu hồi một access token phía Dropbox. ⚠️ Khác Google: Dropbox xác thực lệnh gọi revoke
     * BẰNG chính token cần thu hồi (header {@code Authorization: Bearer <token>}), không nhận nó
     * như một tham số của một token quản trị khác — nên chỉ access token thu hồi được qua đường
     * này, không phải refresh token (Dropbox tự thu hồi cả cặp khi access token gắn với nó bị thu
     * hồi). Không ném khi Dropbox trả lỗi — best-effort, cùng hợp đồng {@link GoogleOAuthClient#revoke}.
     */
    void revoke(String accessToken);
}
