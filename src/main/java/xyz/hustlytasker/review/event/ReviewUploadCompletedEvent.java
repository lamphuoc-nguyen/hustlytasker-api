package xyz.hustlytasker.review.event;

/**
 * "Một version VIDEO vừa nằm yên trên R2 và cần được đẩy sang Mux" — thay cho
 * {@code inngest.send("review/upload.completed")} của bản Next.js cũ (sequence #29).
 *
 * <p>Được xử lý bởi một {@code @ApplicationModuleListener}, nghĩa là Spring Modulith GHI sự kiện
 * xuống bảng {@code event_publication} trong cùng transaction với việc đổi trạng thái version, rồi
 * mới chạy listener sau khi commit. Hệ quả quan trọng: app chết giữa chừng thì sự kiện vẫn còn đó và
 * được thử lại khi khởi động lại — đúng thứ Inngest cung cấp và là lý do A1 chọn nó.
 *
 * <p><b>Chỉ chứa id, không chứa entity.</b> Payload được serialize thành JSON và có thể nằm trong DB
 * hàng giờ; nhét cả entity vào là tự chuốc một bản sao dữ liệu cũ kỹ. Listener tự đọc lại từ DB.
 */
public record ReviewUploadCompletedEvent(String versionId) {
}
