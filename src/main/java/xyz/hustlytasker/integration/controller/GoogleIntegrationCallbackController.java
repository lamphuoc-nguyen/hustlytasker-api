package xyz.hustlytasker.integration.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.integration.dto.response.OAuthCallbackResult;
import xyz.hustlytasker.integration.service.IntegrationService;

import java.net.URI;

/**
 * Đường TĨNH (không path variable) — bắt buộc phải vậy để khớp {@code redirect_uri} đã đăng ký
 * trước trong Google Cloud Console. Google gọi thẳng vào đây sau khi người dùng đồng ý/huỷ ở màn
 * hình consent, nên KHÔNG nằm dưới {@code /workspaces/{workspaceId}/...} như phần còn lại của
 * module — {@code workspaceId} đi qua {@code state} đã ký (xem {@code OAuthStateSigner}).
 *
 * <p>KHÔNG nằm trong {@code publicPaths} của {@code SecurityConfig} — request tới đây vẫn cần xác
 * thực, và trình duyệt tự mang theo cookie JWT của phiên hiện tại (điều hướng top-level, GET,
 * {@code SameSite=Lax} cho phép). Rơi vào {@code .anyRequest().authenticated()} mặc định.
 */
@RestController
@RequiredArgsConstructor
public class GoogleIntegrationCallbackController {

    private final IntegrationService integrationService;

    @Value("${app.oauth2.redirect-uri:http://localhost:3000/auth/oauth2/callback}")
    private String frontendRedirectUri;

    @GetMapping("/api/v1/integrations/google/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        OAuthCallbackResult result = integrationService.handleGoogleCallback(code, state, error, userDetails.getId());

        URI redirect = UriComponentsBuilder.fromUriString(frontendRedirectUri)
                .queryParam("integration", result.provider())
                .queryParam("status", result.status().name().toLowerCase())
                .build()
                .toUri();

        return ResponseEntity.status(HttpStatus.FOUND).location(redirect).build();
    }
}
