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
 * Bản thật của {@link GoogleOAuthClient} — {@code RestClient}, base URL hardcode-mặc-định
 * (override được CHỈ để test — xem {@code app.integration.google.*} ở {@code application.yml}),
 * đúng khuôn {@code MuxServiceImpl} của F06.
 *
 * <p>Fail lúc DÙNG (không phải lúc BOOT) khi thiếu {@code GOOGLE_CLIENT_ID}/{@code _SECRET} — cùng
 * lý do {@link xyz.hustlytasker.integration.scan.CloudScannerImpl}: đăng nhập Google là tính năng
 * TUỲ CHỌN của toàn hệ thống, thiếu credential không được kéo cả app xuống theo.
 */
@Slf4j
@Component
public class GoogleOAuthClientImpl implements GoogleOAuthClient {

    // "email" cộng thêm drive.readonly (không phải "openid") — chỉ để gọi được userinfo lấy địa
    // chỉ email hiển thị trong `IntegrationResponse.accountEmail`; KHÔNG kéo qua nhánh OIDC (cùng
    // quyết định "không openid" mà GoogleOAuth2ClientConfig đã ghim cho luồng đăng nhập — ở đây
    // không dùng oauth2Login nên nhánh OIDC không áp dụng, nhưng giữ nguyên tắc cho nhất quán).
    private static final String SCOPE = "https://www.googleapis.com/auth/drive.readonly email";

    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String authBaseUrl;
    private final RestClient tokenClient;
    private final RestClient apiClient;
    private final Clock clock;

    public GoogleOAuthClientImpl(
            @Value("${app.oauth2.google.client-id:}") String clientId,
            @Value("${app.oauth2.google.client-secret:}") String clientSecret,
            @Value("${app.base-url}") String appBaseUrl,
            @Value("${app.integration.google.auth-base-url}") String authBaseUrl,
            @Value("${app.integration.google.token-base-url}") String tokenBaseUrl,
            @Value("${app.integration.google.api-base-url}") String apiBaseUrl,
            Clock clock
    ) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        // TĨNH, không mang workspaceId — redirect_uri của OAuth phải khớp CHÍNH XÁC một chuỗi đã
        // đăng ký trước trong Google Cloud Console. workspaceId đi qua `state` đã ký (OAuthStateSigner).
        this.redirectUri = appBaseUrl + "/api/v1/integrations/google/callback";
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
        return UriComponentsBuilder.fromUriString(authBaseUrl + "/o/oauth2/v2/auth")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("response_type", "code")
                .queryParam("scope", SCOPE)
                // access_type=offline + prompt=consent: CẢ HAI bắt buộc để luôn nhận refresh_token.
                // Thiếu prompt=consent, Google chỉ cấp refresh_token ở lần đồng ý ĐẦU TIÊN của tài
                // khoản đó — một lượt "kết nối lại" sau sẽ không có refresh_token trong response.
                .queryParam("access_type", "offline")
                .queryParam("prompt", "consent")
                .queryParam("state", state)
                .encode(StandardCharsets.UTF_8)
                .build()
                .toUriString();
    }

    @Override
    public TokenResult exchangeCode(String code) {
        requireConfigured();
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("code", code);
        form.add("redirect_uri", redirectUri);
        form.add("grant_type", "authorization_code");
        return exchangeForm(form);
    }

    @Override
    public TokenResult refresh(String refreshToken) {
        requireConfigured();
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("refresh_token", refreshToken);
        form.add("grant_type", "refresh_token");
        TokenResult result = exchangeForm(form);
        // Google KHÔNG LUÔN trả refresh_token mới ở lượt refresh — giữ cái cũ nếu response thiếu.
        return result.refreshToken() != null ? result
                : new TokenResult(result.accessToken(), refreshToken, result.expiresAt(), result.accountEmail());
    }

    private TokenResult exchangeForm(MultiValueMap<String, String> form) {
        Map<?, ?> body;
        try {
            body = tokenClient.post()
                    .uri("/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(Map.class);
        } catch (Exception e) {
            log.warn("P2: đổi code/refresh token với Google thất bại — {}", e.getMessage());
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
            Map<?, ?> userinfo = apiClient.get()
                    .uri("/oauth2/v2/userinfo")
                    .header("Authorization", "Bearer " + accessToken)
                    .retrieve()
                    .body(Map.class);
            return userinfo != null ? (String) userinfo.get("email") : null;
        } catch (Exception e) {
            log.warn("P2: không lấy được email tài khoản Google (không chặn việc kết nối) — {}", e.getMessage());
            return null;
        }
    }

    @Override
    public void revoke(String token) {
        requireConfigured();
        try {
            tokenClient.post()
                    .uri(uriBuilder -> uriBuilder.path("/revoke").queryParam("token", token).build())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            // Cố ý KHÔNG ném — revoke là best-effort, không được chặn việc xoá hàng cục bộ.
            // Xem javadoc IntegrationServiceImpl.revokeIntegrationToken.
            log.warn("P2: thu hồi token phía Google thất bại (không chặn việc gỡ liên kết cục bộ) — {}",
                    e.getMessage());
        }
    }
}
