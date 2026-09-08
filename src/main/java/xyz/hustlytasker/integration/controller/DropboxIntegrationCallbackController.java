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
 * Bản Dropbox của {@link GoogleIntegrationCallbackController} — đường TĨNH riêng
 * ({@code /api/v1/integrations/dropbox/callback}, khác path với Google), vì cùng lý do: mỗi
 * provider đăng ký MỘT {@code redirect_uri} cố định riêng trong app console của nó, hai provider
 * không được dùng chung một đường callback dù logic xử lý giống hệt nhau (đã gộp ở tầng service,
 * xem {@code IntegrationServiceImpl.handleOAuthCallback}).
 */
@RestController
@RequiredArgsConstructor
public class DropboxIntegrationCallbackController {

    private final IntegrationService integrationService;

    @Value("${app.oauth2.redirect-uri:http://localhost:3000/auth/oauth2/callback}")
    private String frontendRedirectUri;

    @GetMapping("/api/v1/integrations/dropbox/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        OAuthCallbackResult result = integrationService.handleDropboxCallback(code, state, error, userDetails.getId());

        URI redirect = UriComponentsBuilder.fromUriString(frontendRedirectUri)
                .queryParam("integration", result.provider())
                .queryParam("status", result.status().name().toLowerCase())
                .build()
                .toUri();

        return ResponseEntity.status(HttpStatus.FOUND).location(redirect).build();
    }
}
