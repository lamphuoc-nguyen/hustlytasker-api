package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.dto.response.PortalNotifySubscriptionResponse;
import xyz.hustlytasker.portal.dto.response.PortalUnsubscribePreviewResponse;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.service.ClientPortalSubscriptionService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalOtpGenerator;
import xyz.hustlytasker.portal.util.PortalTokenHasher;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * F09 D3. Xem javadoc {@link ClientPortalSubscriptionService} về vì sao chặn vét cạn dựa vào Redis thay
 * vì một cột {@code attempts}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientPortalSubscriptionServiceImpl implements ClientPortalSubscriptionService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** Cùng 10 phút mặc định với {@code app.review.share.pin-ttl-minutes} của F08 D2 — không thêm một
     * key config thứ hai chỉ để giữ cùng một con số. */
    private static final long PIN_TTL_MINUTES = 10;

    private final ClientShareLinkRepository shareLinkRepository;
    private final ClientRepository clientRepository;
    private final RateLimitService rateLimitService;
    private final EmailService emailService;
    private final Clock clock;
    private final AgencyBrandService agencyBrandService;

    @Override
    @Transactional
    public void requestNotifyPin(ShareLinkScope scope, String email) {
        String normalized = normalizeEmail(email);
        if (normalized == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }

        String pin = PortalOtpGenerator.generate6DigitPin();
        LocalDateTime expiresAt = LocalDateTime.now(clock).plusMinutes(PIN_TTL_MINUTES);
        shareLinkRepository.requestNotifyPin(scope.shareLinkId(), normalized, PortalTokenHasher.hash(pin), expiresAt);

        String displayName = clientRepository.findById(scope.rootClientId())
                .map(Client::getName)
                .orElse("khách hàng của bạn");
        emailService.sendPortalNotifyPin(normalized, pin, displayName,
                agencyBrandService.forProfile(scope.profileId()).toMailBrand());

        AUDIT_LOG.info("event=PORTAL_NOTIFY_PIN_REQUESTED shareLinkId={}", scope.shareLinkId());
    }

    @Override
    @Transactional
    public PortalNotifySubscriptionResponse verifyNotifyPin(ShareLinkScope scope, String code) {
        ClientShareLink link = shareLinkRepository.findById(scope.shareLinkId())
                .orElseThrow(() -> new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE));

        // Không có mã đang chờ, hoặc đã hết hạn — gộp chung PORTAL_NOTIFY_PIN_INVALID, không tách
        // riêng: tách ra là trả lời hộ kẻ dò rằng link này có đang chờ xác minh hay không (cùng lý lẽ
        // GUEST_PIN_INVALID của F08 D2).
        if (link.getNotifyEmailCodeHash() == null || link.getNotifyEmailPending() == null
                || link.getNotifyEmailCodeExpiresAt() == null
                || link.getNotifyEmailCodeExpiresAt().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.PORTAL_NOTIFY_PIN_INVALID);
        }

        // OC A3 (OPEN_ITEMS N47-3): kiểm trần TRƯỚC khi so hash — đã khoá thì mã đúng cũng bị từ chối.
        if (rateLimitService.isPortalNotifyPinAttemptsExhausted(scope.shareLinkId())) {
            throw new AppException(ErrorCode.PORTAL_NOTIFY_PIN_TOO_MANY_ATTEMPTS);
        }

        String expectedHash = link.getNotifyEmailCodeHash();
        if (!expectedHash.equals(PortalTokenHasher.hash(code.trim()))) {
            // KHÔNG có cột attempts để ghi (xem javadoc interface) — bộ đếm sống ở Redis, không cần
            // noRollbackFor vì không có gì để rollback: nhánh sai mã không ghi DB nào cả.
            if (!rateLimitService.isPortalNotifyPinAttemptAllowed(scope.shareLinkId())) {
                throw new AppException(ErrorCode.PORTAL_NOTIFY_PIN_TOO_MANY_ATTEMPTS);
            }
            throw new AppException(ErrorCode.PORTAL_NOTIFY_PIN_INVALID);
        }

        int updated = shareLinkRepository.markNotifyEmailVerified(
                scope.shareLinkId(), LocalDateTime.now(clock), PortalOtpGenerator.generateUnsubToken(), expectedHash);
        if (updated == 0) {
            // Race: một request khác đã xin mã mới hoặc verify xong giữa lúc đọc và lúc ghi ở trên.
            throw new AppException(ErrorCode.PORTAL_NOTIFY_PIN_INVALID);
        }

        AUDIT_LOG.info("event=PORTAL_NOTIFY_PIN_VERIFIED shareLinkId={}", scope.shareLinkId());
        return PortalNotifySubscriptionResponse.builder()
                .status("VERIFIED")
                // Client copy: English only (owner rule 2026-10-04, spec §12).
                .message("Your email is verified. You'll get updates at this address.")
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PortalUnsubscribePreviewResponse previewUnsubscribe(String token) {
        ClientShareLink link = requireByUnsubToken(token);
        return PortalUnsubscribePreviewResponse.builder()
                .maskedEmail(maskEmail(link.getNotifyEmail()))
                .alreadyUnsubscribed(link.getNotifyEmailVerifiedAt() == null)
                .build();
    }

    @Override
    @Transactional
    public PortalNotifySubscriptionResponse unsubscribe(String token) {
        ClientShareLink link = requireByUnsubToken(token);

        if (link.getNotifyEmailVerifiedAt() == null) {
            // Bấm lại link cũ trong hộp thư là chuyện bình thường, không phải lỗi — cùng F08 D3.
            return PortalNotifySubscriptionResponse.builder()
                    .status("UNSUBSCRIBED")
                    .message("You had already unsubscribed from updates for this item.")
                    .build();
        }

        shareLinkRepository.unsubscribeNotifyEmail(token);
        AUDIT_LOG.info("event=PORTAL_NOTIFY_UNSUBSCRIBED shareLinkId={}", link.getId());

        return PortalNotifySubscriptionResponse.builder()
                .status("UNSUBSCRIBED")
                .message("You have unsubscribed from updates for this item.")
                .build();
    }

    private ClientShareLink requireByUnsubToken(String token) {
        if (token == null || token.isBlank()) {
            throw new AppException(ErrorCode.PORTAL_NOTIFY_UNSUB_TOKEN_INVALID);
        }
        return shareLinkRepository.findByNotifyEmailUnsubToken(token)
                .orElseThrow(() -> new AppException(ErrorCode.PORTAL_NOTIFY_UNSUB_TOKEN_INVALID));
    }

    private static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return email.toLowerCase().trim();
    }

    private static String maskEmail(String email) {
        if (email == null) {
            return null;
        }
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        String local = email.substring(0, at);
        return local.charAt(0) + "*****" + local.charAt(local.length() - 1) + email.substring(at);
    }
}
