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
     */
    void subscribeGuestOnDecision(ShareLink share, String assetId, GuestSession guest);

    /** D2 — khách tự xin lại mã (mã cũ hết hạn, thư lạc). Mọi mã còn sống của cặp này bị giết trước. */
    void requestGuestPin(String slug, String unlockToken, String email, String requestIp);

    /** D2 — nhập mã. Bộ đếm {@code attempts} PHẢI sống sót qua exception; xem impl. */
    GuestSubscriptionResponse verifyGuestPin(String slug, String unlockToken, String email, String code, String requestIp);

    /** D3 — xem trước, KHÔNG đổi gì. Tồn tại vì {@code GET} không được có tác dụng phụ. */
    UnsubscribePreviewResponse previewUnsubscribe(String token);

    /** D3 — huỷ thật. Bấm lại lần hai là 200 no-op, không phải lỗi. */
    GuestSubscriptionResponse unsubscribeGuestByToken(String token);

    /**
     * D4 — thay thế stub {@code TODO(F08)} của F07 §5.2 (msg#31 của sequence F07). Gửi cho đúng tập
     * A11 và không ai khác.
     */
    void notifyGuestsOfAsset(String assetId, String shareSlug);

    /**
     * RV E6 — khách đang xem (phiên của {@code guestToken}, bắt buộc có sẵn ⇒ thiếu 1163) có đang nhận thư về
     * {@code assetId} không. Asset phải nằm trong link (1164). Dòng đang chờ PIN là CHƯA đăng ký.
     */
    xyz.hustlytasker.review.dto.response.GuestNotificationStatusResponse getGuestNotificationStatus(
            String slug, String unlockToken, String guestToken, String assetId);
}
