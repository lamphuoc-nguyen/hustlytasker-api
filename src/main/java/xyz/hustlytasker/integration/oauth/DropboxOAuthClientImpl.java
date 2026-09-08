package xyz.hustlytasker.integration.oauth;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * Bản thật của {@link DropboxOAuthClient} — cùng khuôn {@link GoogleOAuthClientImpl}: {@code RestClient},
 * base URL hardcode-mặc-định (override được CHỈ để test), fail lúc DÙNG (không phải lúc BOOT) khi
 * thiếu {@code DROPBOX_APP_KEY}/{@code DROPBOX_APP_SECRET} — kết nối Dropbox là tính năng TUỲ CHỌN.
 *
 * <p>⚠️ BA host khác nhau, không phải một như phần lớn provider: {@code www.dropbox.com} cho màn
 * hình đồng ý, {@code api.dropbox.com} cho đổi/làm mới token, {@code api.dropboxapi.com} cho mọi lệnh
 * gọi API nội dung (quét, lấy email, thu hồi). Nhầm host nào trong ba cái cũng ném lỗi Dropbox chứ
 * không phải lỗi kết nối — xem `dropbox.tech/developers/using-oauth-2-0-with-offline-access` (nguồn
 * chốt ba host này, 2026-09-08).
 */
@Slf4j
@Component
public class DropboxOAuthClientImpl implements DropboxOAuthClient {

    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String authBaseUrl;
    private final RestClient tokenClient;
    private final RestClient apiClient;
    private final Clock clock;

    public DropboxOAuthClientImpl(
            @Value("${app.oauth2.dropbox.client-id:}") String clientId,
            @Value("${app.oauth2.dropbox.client-secret:}") String clientSecret,
            @Value("${app.base-url}") String appBaseUrl,
            @Value("${app.integration.dropbox.auth-base-url}") String authBaseUrl,
            @Value("${app.integration.dropbox.token-base-url}") String tokenBaseUrl,
            @Value("${app.integration.dropbox.api-base-url}") String apiBaseUrl,
            Clock clock
    ) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        // TĨNH, không mang workspaceId — cùng lý do redirectUri của Google. Path riêng cho Dropbox
        // vì redirect_uri phải khớp CHÍNH XÁC một chuỗi đã đăng ký trước trong Dropbox App Console,
        // và hai provider không được dùng chung một đường callback.
        this.redirectUri = appBaseUrl + "/api/v1/integrations/dropbox/callback";
        this.authBaseUrl = authBaseUrl;
        this.tokenClient = RestClient.builder().baseUrl(tokenBaseUrl).build();
        this.apiClient = RestClient.builder().baseUrl(apiBaseUrl).build();
        this.clock = clock;
    }

    private void requireConfigured() {
        if (clientId.isBlank() || clientSecret.isBlank()) {
            throw new AppException(ErrorCode.INTEGRATION_SCAN_NOT_IMPLEMENTED);
        }
    }

    @Override
    public String buildAuthorizationUrl(String state) {
        requireConfigured();
        return UriComponentsBuilder.fromUriString(authBaseUrl + "/oauth2/authorize")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("response_type", "code")
                // Bắt buộc để nhận refresh_token — khác Google (access_type=offline), Dropbox chỉ
                // cần MỘT tham số này (không có tương đương prompt=consent: Dropbox luôn hỏi lại
                // đồng ý ở mỗi lượt authorize, không cache như Google).
                .queryParam("token_access_type", "offline")
                .queryParam("state", state)
                .encode(StandardCharsets.UTF_8)
                .build()
                .toUriString();
    }

    @Override
    public TokenResult exchangeCode(String code) {
        requireConfigured();
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("grant_type", "authorization_code");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("redirect_uri", redirectUri);
        return exchangeForm(form);
    }

    @Override
    public TokenResult refresh(String refreshToken) {
        requireConfigured();
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("refresh_token", refreshToken);
        form.add("grant_type", "refresh_token");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        TokenResult result = exchangeForm(form);
        // Dropbox KHÔNG trả refresh_token ở lượt refresh (nó không xoay vòng) — giữ cái cũ, cùng
        // khuôn GoogleOAuthClientImpl.refresh (ở đó là "không LUÔN trả"; ở đây là "không bao giờ trả").
        return result.refreshToken() != null ? result
                : new TokenResult(result.accessToken(), refreshToken, result.expiresAt(), result.accountEmail());
    }

    private TokenResult exchangeForm(MultiValueMap<String, String> form) {
        Map<?, ?> body;
        try {
            body = tokenClient.post()
                    .uri("/oauth2/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(Map.class);
        } catch (Exception e) {
            log.warn("P2: đổi code/refresh token với Dropbox thất bại — {}", e.getMessage());
            throw new AppException(ErrorCode.INTEGRATION_OAUTH_EXCHANGE_FAILED);
        }
        if (body == null || body.get("access_token") == null) {
            throw new AppException(ErrorCode.INTEGRATION_OAUTH_EXCHANGE_FAILED);
        }
        String accessToken = (String) body.get("access_token");
        String refreshToken = (String) body.get("refresh_token");
        Number expiresIn = (Number) body.get("expires_in");
        LocalDateTime expiresAt = expiresIn != null
                ? LocalDateTime.now(clock).plusSeconds(expiresIn.longValue())
                : null;
        String accountEmail = fetchEmail(accessToken);
        return new TokenResult(accessToken, refreshToken, expiresAt, accountEmail);
    }

    /** Không thiết yếu cho luồng nối tích hợp — lỗi ở đây KHÔNG được chặn cả lượt connect. */
    private String fetchEmail(String accessToken) {
        try {
            // RPC-style: Dropbox đòi Content-Type: application/json ngay cả với thân rỗng.
            Map<?, ?> account = apiClient.post()
                    .uri("/2/users/get_current_account")
                    .header("Authorization", "Bearer " + accessToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(Map.class);
            return account != null ? (String) account.get("email") : null;
        } catch (Exception e) {
            log.warn("P2: không lấy được email tài khoản Dropbox (không chặn việc kết nối) — {}", e.getMessage());
            return null;
        }
    }

    @Override
    public void revoke(String accessToken) {
        requireConfigured();
        try {
            // Dropbox xác thực lệnh gọi revoke BẰNG chính token cần thu hồi — không có tham số
            // "token" nào khác trong thân/query. Xem javadoc DropboxOAuthClient.revoke.
            apiClient.post()
                    .uri("/2/auth/token/revoke")
                    .header("Authorization", "Bearer " + accessToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            // Cố ý KHÔNG ném — revoke là best-effort, không được chặn việc xoá hàng cục bộ.
            log.warn("P2: thu hồi token phía Dropbox thất bại (không chặn việc gỡ liên kết cục bộ) — {}",
                    e.getMessage());
        }
    }
}
