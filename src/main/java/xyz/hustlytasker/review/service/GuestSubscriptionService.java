package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.GuestSubscriptionResponse;
import xyz.hustlytasker.review.dto.response.UnsubscribePreviewResponse;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ShareLink;

/**
 * F08 Giai đoạn D — {@code GuestSubscribeLib}: đăng ký nhận thư của khách, PIN double-opt-in, huỷ
 * đăng ký, và đường gửi thư thật cho khách.
 *
 * <p><b>Bất biến của cả cụm, đọc trước khi sửa bất kỳ method nào ở đây:</b>
 * <ol>
 *   <li><b>Một cú bấm duyệt video KHÔNG phải một sự đồng ý nhận thư.</b> Quyết định chỉ tạo dòng
 *       <i>pending</i>; chỉ {@link #verifyGuestPin} mới đóng dấu {@code verifiedAt} (A12). Đây là lý
 *       do {@code V10} tồn tại.</li>
 *   <li><b>Chỉ tập đã xác minh và chưa huỷ mới nhận thư</b> (A11). {@code GuestSession} — nơi khách
 *       gõ tên+email để bình luận — KHÔNG phải danh sách nhận thư.</li>
 *   <li><b>Đã huỷ là đã huỷ.</b> Không đường nào trong cụm này được mở lại một đăng ký đã
 *       {@code unsubscribedAt}, kể cả khi khách quyết định lại hay nhập đúng một mã PIN mới.</li>
 * </ol>
 */
public interface GuestSubscriptionService {

    /**
     * D1, msg#49 — gọi từ đường quyết định của khách. Tạo đăng ký <b>đang chờ</b> và phát PIN, đúng
     * một lần cho mỗi {@code (email, assetId)}.
     *
     * <p>KHÔNG ném lỗi: đây là một tác dụng phụ của quyết định, không phải điều kiện để quyết định
     * thành công. Hỏng ở đây thì khách vẫn phải nhận 200 cho cú bấm duyệt của họ.
     *
     * <p>W7: never called for a personal-link session (a client contact — GuestDecisionServiceImpl), and does nothing for
     * an address that opted out of the agency's client emails (V74 {@code ClientEmailOptOut}): no row, no PIN.
     */
    void subscribeGuestOnDecision(ShareLink share, String assetId, GuestSession guest);

    /**
     * D2 — khách tự xin lại mã (mã cũ hết hạn, thư lạc). Mọi mã còn sống của cặp này bị giết trước. W7: an opted-out
     * address gets no code, answered exactly like a sent one.
     */
    void requestGuestPin(String slug, String unlockToken, String email, String requestIp);

    /** D2 — nhập mã. Bộ đếm {@code attempts} PHẢI sống sót qua exception; xem impl. */
    GuestSubscriptionResponse verifyGuestPin(String slug, String unlockToken, String email, String code, String requestIp);

    /** D3 — xem trước, KHÔNG đổi gì. Tồn tại vì {@code GET} không được có tác dụng phụ. */
    UnsubscribePreviewResponse previewUnsubscribe(String token);

    /** D3 — huỷ thật. Bấm lại lần hai là 200 no-op, không phải lỗi. */
    GuestSubscriptionResponse unsubscribeGuestByToken(String token);

    /**
     * D4, status automation v2 W5-D — the A11 set as client-message recipients: the VERIFIED, not-unsubscribed subscribers
     * of these cuts, ONE per normalised email (a person following three outputs of a parent is one person), email only,
     * each with the unsubscribe link of their first subscription in {@code assetIds} order — the same link the old
     * "new version" email carried. Nobody else: a typed {@code GuestSession} email or a pending PIN is not consent.
     *
     * <p>Replaces {@code notifyGuestsOfAsset(s)} (the Vietnamese "Có bản mới" email): what used to be mailed here is now the
     * READY_FOR_REVIEW client message, sent through the client channels to these people together with the task's invited
     * contacts (a contact wins over a subscriber with the same address). W7: an address that opted out of the agency's
     * client emails (V74) is left out, verified subscription or not.
     *
     * @param reviewLink the {@code /r/} link the message opens for them (a subscriber has no personal link); nullable
     */
    java.util.List<xyz.hustlytasker.clientchannel.api.ClientRecipient> subscribersOf(java.util.Collection<String> assetIds,
                                                                                    String reviewLink);

    /**
     * W5 review fix (spec §11 rows "Khách yêu cầu sửa" / "Khách duyệt", AC31) — the TRANSACTIONAL confirmation of a
     * typed-name guest's own decision on {@code /r/} ("we received your feedback", "your approval is recorded", the T2
     * "your notes were sent to the team"): ONE email to the address they typed, which already got the PIN email of
     * {@link #subscribeGuestOnDecision} — so it reaches no address the review link has not already written to. It needs
     * a subscription row of that address on one of {@code assetIds} (pending or verified), whose unsubscribe link it
     * carries; and it is never sent once the address unsubscribed from any of them ("unsubscribed is unsubscribed").
     * This is not consent to updates: {@link #subscribersOf} (new versions, completion) still needs the verified PIN.
     *
     * @return the recipient (email only), or empty — no row, an unsubscribed one, or an address that opted out of the
     *         agency's client emails (W7)
     */
    java.util.Optional<xyz.hustlytasker.clientchannel.api.ClientRecipient> decisionConfirmationRecipient(
            String email, java.util.Collection<String> assetIds, String reviewLink);

    /**
     * RV E6 — khách đang xem (phiên của {@code guestToken}, bắt buộc có sẵn ⇒ thiếu 1163) có đang nhận thư về
     * {@code assetId} không. Asset phải nằm trong link (1164). Dòng đang chờ PIN là CHƯA đăng ký.
     */
    xyz.hustlytasker.review.dto.response.GuestNotificationStatusResponse getGuestNotificationStatus(
            String slug, String unlockToken, String guestToken, String assetId);
}
