package xyz.hustlytasker.review.event;

import xyz.hustlytasker.review.entity.GuestDecision;
import xyz.hustlytasker.review.entity.ReviewState;

/**
 * F08 C9 (msg#57) — sự kiện {@code review/decision.recorded} mà bản Next.js cũ gửi sang Inngest.
 *
 * <p><b>DURABLE</b> ({@code @ApplicationModuleListener} + bảng {@code event_publication} của V6),
 * KHÁC {@link TaskSentToClientEvent} một dòng ở trên vốn cố ý KHÔNG durable. Hai việc khác nhau về
 * bản chất: bridge của F07 là "gửi thông báo, tốt thì tốt"; job này là bản sao lưu của một cú ĐỒNG BỘ
 * TRẠNG THÁI — nếu đường đồng bộ đã commit của C6/C7 thất bại giữa chừng, Task sẽ đứng lệch với
 * quyết định mà khách ĐÃ nhận 200. Đúng lúc cần retry vĩnh viễn, đúng thứ Inngest ("retries 4") làm
 * cho bản cũ.
 *
 * <p><b>{@code decidedState} và {@code head} là ảnh chụp tại thời điểm quyết định, không phải sự
 * thật hiện tại.</b> Listener dùng chúng làm mốc so sánh cho phép kiểm {@code superseded} (msg#62):
 * nếu đọc lại DB thấy {@code reviewState} đã khác {@code decidedState}, hoặc bản này không còn là
 * HEAD nữa, thì quyết định này đã bị một quyết định mới hơn (hoặc một version mới hơn) vượt qua —
 * bỏ hẳn, không đồng bộ, vì đồng bộ lúc đó chính là ÂM THẦM LÙI trạng thái mới về trạng thái cũ.
 * Đây là rủi ro số 1 của F08 trong §6 checklist; đừng "đơn giản hoá" bằng cách đọc lại tất cả.
 *
 * <p>{@code taskId} có thể null (asset chưa gắn Task) — listener bỏ qua bước đồng bộ Task, không lỗi.
 *
 * <p><b>Spec v2 (2026-10-03), hai trường mới ở cuối</b> — một sự kiện cũ còn nằm trong {@code event_publication} thì
 * thiếu chúng và được đọc ra {@code null} (hành vi cũ):
 * <ul>
 *   <li>{@code decisionKey}: danh tính của quyết định (id dòng {@code ReviewActivity} của nó) — khoá R8 của dòng lịch sử
 *       "bỏ qua", để đường đồng bộ và listener backup không ghi hai lần.</li>
 *   <li>{@code taskStatus}: status của Task NGAY TRƯỚC khi đường đồng bộ chạy. Task đã rời status đó thì đường đồng bộ
 *       đã làm xong (hoặc người khác đã đổi task) — backup không được kéo nó thêm lần nữa, kể cả khi quyết định chưa bị
 *       vượt qua ở mức version (Revision fallback giờ rộng hơn, AC12).</li>
 * </ul>
 */
public record GuestDecisionRecordedEvent(
        String workspaceId,
        String shareLinkId,
        String assetId,
        String versionId,
        String taskId,
        String guestSessionId,
        GuestDecision decision,
        ReviewState decidedState,
        boolean head,
        String decisionKey,
        String taskStatus
) {

    /** The pre-v2 shape (no decision key, no task status): the backup then behaves as before. */
    public GuestDecisionRecordedEvent(String workspaceId, String shareLinkId, String assetId, String versionId,
                                      String taskId, String guestSessionId, GuestDecision decision,
                                      ReviewState decidedState, boolean head) {
        this(workspaceId, shareLinkId, assetId, versionId, taskId, guestSessionId, decision, decidedState, head,
                null, null);
    }
}
