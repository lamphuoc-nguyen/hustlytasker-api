package xyz.hustlytasker.review.event;

/**
 * RV Giai đoạn B ({@code RV-1}) — một version vừa sang {@code READY} và cả nó lẫn asset của nó còn sống: VIDEO qua Mux
 * (webhook hoặc đối chiếu janitor), ẢNH ngay lúc {@code complete} (RV H2, {@code Q-RV-20}).
 *
 * <p><b>DURABLE</b> ({@code @ApplicationModuleListener} + bảng {@code event_publication} của V6), khác
 * {@code TaskSentToClientEvent}. Lý do: phần đồng bộ Task là thứ luồng review KHÔNG chạy được nếu thiếu —
 * approve-send đòi A2/A4/A7, và chỉ cạnh này đưa task tới A2 mà không cần ai đổi status tay. Chạy ở một
 * transaction RIÊNG sau khi READY commit: lỗi phía Task không bao giờ được làm version mất READY (hệ cũ
 * {@code inngest.ts}, bình luận "Best-effort: the version is already READY").
 *
 * <p><b>Ảnh cũng phát ({@code Q-RV-20}, chủ dự án chốt 2026-09-11 — bỏ D-RV-4).</b> Hệ cũ không đồng bộ Task ở đường ảnh
 * nên link khách cũ vẫn sống và khách thấy ngay bản chưa ai duyệt. Java đi đúng luồng video: thu hồi link, task về A2
 * để nội bộ duyệt, {@code approve-send} tạo link mới — khách chỉ thấy bản đã qua duyệt và duyệt/góp ý luôn gắn đúng
 * version đã gửi.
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
