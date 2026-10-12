package xyz.hustlytasker.crm.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.util.IpUtil;
import xyz.hustlytasker.crm.dto.request.ClientInviteTokenRequest;
import xyz.hustlytasker.crm.dto.response.ClientContactUnsubscribeResponse;
import xyz.hustlytasker.crm.dto.response.ClientInviteLandingResponse;
import xyz.hustlytasker.crm.service.ClientContactService;
import xyz.hustlytasker.crm.service.ClientInviteService;

/**
 * W5-C — the two public doors of the contact directory, used by people with no account: opening a personal link (FE
 * {@code /r/i/{token}}) and opting out of client emails (FE {@code /r/contact-unsubscribe?token=}). Both paths are exact
 * entries of {@code SecurityConfig}'s public + CSRF-exempt lists — a THIRD token space, kept apart from {@code /r/} share
 * slugs and {@code /share} portal tokens like those two are kept apart from each other.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Client invites (public)", description = "W5-C: personal review links and the contact email opt-out")
public class ClientInvitePublicController {

    private final ClientInviteService clientInviteService;
    private final ClientContactService clientContactService;
    private final RateLimitService rateLimitService;

    @PostMapping("/api/v1/client-invites/open")
    @Operation(summary = "Open a personal link: READY (slug + guest token) or NOTHING_TO_REVIEW; dead links 404 · 1591")
    public ResponseEntity<ApiResponse<ClientInviteLandingResponse>> open(
            @Valid @RequestBody ClientInviteTokenRequest request,
            HttpServletRequest httpRequest
    ) {
        // Same limiter as the typed-name identity step: both create a guest session anonymously.
        if (!rateLimitService.isGuestIdentityAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                clientInviteService.open(request.getToken(), httpRequest.getHeader("User-Agent"))));
    }

    @GetMapping("/api/v1/client-contacts/unsubscribe")
    @Operation(summary = "Preview the email opt-out (masked address). Changes nothing — POST does.")
    public ResponseEntity<ApiResponse<ClientContactUnsubscribeResponse>> previewUnsubscribe(
            @RequestParam String token,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestUnsubscribeAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientContactService.previewUnsubscribe(token)));
    }

    @PostMapping("/api/v1/client-contacts/unsubscribe")
    @Operation(summary = "Stop client emails to this contact (other channels unchanged). Clicking again is still 200.")
    public ResponseEntity<ApiResponse<ClientContactUnsubscribeResponse>> unsubscribe(
            @Valid @RequestBody ClientInviteTokenRequest request,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestUnsubscribeAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientContactService.unsubscribe(request.getToken())));
    }
}
