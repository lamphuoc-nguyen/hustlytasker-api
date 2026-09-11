package xyz.hustlytasker.review.event;

/**
 * RV Giai đoạn B ({@code RV-1}) — một version VIDEO vừa sang {@code READY} qua Mux (webhook hoặc đối chiếu
 * janitor) và asset của nó còn sống.
 *
 * <p><b>DURABLE</b> ({@code @ApplicationModuleListener} + bảng {@code event_publication} của V6), khác
 * {@code TaskSentToClientEvent}. Lý do: phần đồng bộ Task là thứ luồng review KHÔNG chạy được nếu thiếu —
 * approve-send đòi A2/A4/A7, và chỉ cạnh này đưa task tới A2 mà không cần ai đổi status tay. Chạy ở một
 * transaction RIÊNG sau khi READY commit: lỗi phía Task không bao giờ được làm video mất READY (hệ cũ
 * {@code inngest.ts}, bình luận "Best-effort: the version is already READY").
 *
 * <p>Chỉ phát ở đường video. Đường ảnh của hệ cũ ({@code upload-service.ts driveCompletion}) không đồng bộ
 * Task — xem D-RV-4 của {@code RV_REVIEW_COMPLETION_CHECKLIST.md}.
 *
 * <p>{@code taskId} cố ý KHÔNG mang theo: listener đọc lại asset lúc chạy, nên asset bị gỡ khỏi task hoặc
 * vào thùng rác trong khoảng giữa sẽ được thấy.
 */
public record ReviewVersionReadyEvent(
        String workspaceId,
        String assetId,
        String versionId,
        String uploaderId
) {
}
