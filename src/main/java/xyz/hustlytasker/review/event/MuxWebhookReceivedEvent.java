package xyz.hustlytasker.review.event;

/**
 * "Vừa ghi sổ một webhook Mux chưa từng thấy" — thay cho
 * {@code inngest.send("review/mux.event.received")} (sequence #43).
 *
 * <p>Controller trả {@code 200} cho Mux NGAY sau khi ghi sổ, không xử lý đồng bộ trong request đó.
 * Lý do: Mux coi mọi response chậm hoặc lỗi là thất bại và sẽ retry; buộc nó chờ ta cập nhật DB,
 * gửi notification, v.v. là tự tạo ra một cơn bão retry mỗi khi một bước phụ chậm đi.
 *
 * <p>Chỉ mang {@code webhookEventId} — nội dung đã nằm an toàn trong bảng {@code WebhookEvent}, và
 * listener đọc lại từ đó (sequence #45, "step load-event"). Đây cũng là thứ làm cho việc thử lại an
 * toàn: nguồn sự thật là hàng dữ liệu, không phải payload đi kèm sự kiện.
 */
public record MuxWebhookReceivedEvent(String webhookEventId) {
}
