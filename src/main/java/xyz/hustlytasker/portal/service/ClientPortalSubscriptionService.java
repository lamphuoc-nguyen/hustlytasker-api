package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.response.PortalNotifySubscriptionResponse;
import xyz.hustlytasker.portal.dto.response.PortalUnsubscribePreviewResponse;

/**
 * F09 D3 — OTP {@code notifyEmail*} trên {@code ClientShareLink}. Cùng hình dạng ba method của F08 D2/D3
 * ({@code requestGuestPin}/{@code verifyGuestPin}/{@code unsubscribeGuestByToken}) nhưng khác Ở MỘT điểm
 * quan trọng: bảng này <b>không có cột đếm attempts</b> (khác {@code GuestEmailVerification.attempts}).
 * §1.1 cấm bịa cột schema không có chỗ chứa, nên chặn vét cạn 6 chữ số ở đây dựa vào
 * {@code RateLimitService.isPortalNotifyPinAttemptAllowed} (Redis, key theo {@code shareLinkId}) thay vì
 * một cột {@code attempts} bền vững — yếu hơn F08 D2 một bậc (đếm mất khi Redis mất, không mất khi ai đó
 * restart app như F08 vì DB persist), nhưng trung thực với schema thật thay vì port mù.
 */
public interface ClientPortalSubscriptionService {

    /** msg không vẽ (class diagram {@code requestPortalNotifyEmail}). */
    void requestNotifyPin(ShareLinkScope scope, String email);

    /** {@code verifyPortalNotifyEmail}. */
    PortalNotifySubscriptionResponse verifyNotifyPin(ShareLinkScope scope, String code);

    PortalUnsubscribePreviewResponse previewUnsubscribe(String token);

    /** {@code unsubscribePortalNotify}. Bấm lại link cũ lần nữa vẫn là 200, không phải lỗi (cùng F08 D3). */
    PortalNotifySubscriptionResponse unsubscribe(String token);
}
