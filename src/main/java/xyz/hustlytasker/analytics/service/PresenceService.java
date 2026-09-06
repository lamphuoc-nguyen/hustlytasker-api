package xyz.hustlytasker.analytics.service;

import xyz.hustlytasker.analytics.dto.response.LivePresenceResponse;

import java.util.List;

/**
 * P4 Giai đoạn B — hiện diện người dùng ({@code pingHeartbeat} + {@code getLivePresence}).
 */
public interface PresenceService {

    /**
     * {@code B4}/{@code B5}/{@code B6} + {@code G3} — ghi nhịp tim của <b>chính người đang đăng
     * nhập</b>, và (nếu có {@code trackingSessionId}) cập nhật phiên phân tích của trình duyệt đó.
     *
     * <p>Hai việc trong một lượt gọi là đúng msg#7–8 của sequence diagram: {@code userPresence.upsert}
     * rồi {@code opt [có cookie] session.upsert}. Tách làm hai endpoint sẽ nhân đôi số request của
     * một nhịp 30 giây — đúng thứ {@code Q-P4-4} đã cân nhắc chi phí.
     *
     * @param command xem {@link HeartbeatCommand}; {@code userId} luôn từ {@code SecurityContext}
     */
    void heartbeat(HeartbeatCommand command);

    /**
     * {@code B7} — danh sách người đang online của MỘT profile, cửa sổ 5 phút.
     *
     * @param callerUserId    người gọi, từ {@code SecurityContext}
     * @param activeProfileId profile đang active của người gọi, đọc từ JWT — <b>null thì trả danh
     *                        sách rỗng</b>, đúng msg#25 (<i>"thiếu profileId ⇒ trả mảng rỗng"</i>)
     * @return rỗng nếu người gọi là {@code CLIENT} hoặc chưa chọn profile; không bao giờ {@code null}
     */
    List<LivePresenceResponse> getLivePresence(String callerUserId, String activeProfileId);
}
