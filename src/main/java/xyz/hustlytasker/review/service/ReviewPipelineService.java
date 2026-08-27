package xyz.hustlytasker.review.service;

/**
 * Giai đoạn E của F06: nửa "sau lưng người dùng" của pipeline.
 *
 * <p>Hai đường vào, cả hai đều bất đồng bộ so với request của người dùng:
 * <ol>
 *   <li>Version VIDEO vừa lên xong R2 ⇒ sniff magic-bytes rồi giao việc cho Mux (#33-38).</li>
 *   <li>Mux báo xong hoặc báo lỗi ⇒ lật trạng thái version (#45-49).</li>
 * </ol>
 */
public interface ReviewPipelineService {

    /**
     * E1: ghi sổ một webhook vừa nhận.
     *
     * @return true nếu đây là lần ĐẦU thấy sự kiện này (cần xử lý tiếp); false nếu đã có trong sổ —
     * Mux đang retry, chỉ cần ack (#42).
     */
    boolean recordWebhook(String rawBody);

    /** E2: đẩy một version VIDEO đã lên xong R2 sang Mux. */
    void dispatchToMux(String versionId);

    /** E3: áp dụng một sự kiện webhook đã ghi sổ vào dữ liệu. */
    void applyWebhook(String webhookEventId);

    /**
     * F3: tự đi hỏi Mux xem một version kẹt ở {@code PROCESSING} giờ ra sao, rồi áp dụng kết quả.
     *
     * <p><b>Vì sao cần, dù đã có webhook:</b> trước 2026-08-25, webhook là <b>đường sống duy nhất</b>
     * đưa một version ra khỏi {@code PROCESSING}. Webhook không tới — endpoint chưa đăng ký, secret
     * sai, tunnel chết, Mux hết lượt retry, ta downtime đúng lúc nó gửi — thì version nằm đó
     * <b>vĩnh viễn</b>: không timeout, không FAILED, không một dòng log. Người up nhìn thấy "đang xử
     * lý" mãi mãi. Hai janitor cũ chỉ canh {@code UPLOADING} và {@code UPLOADED}, không ai canh
     * {@code PROCESSING}.
     *
     * <p>Method này biến webhook từ đường sống duy nhất thành <b>đường nhanh</b>: webhook tới thì
     * xong trong vài giây, không tới thì chậm hơn một nhịp cron nhưng vẫn xong. Hai đường dùng chung
     * đúng một hàm áp dụng, nên không có nguy cơ lệch luật giữa chúng, và {@code casMuxReady} lo
     * phần chạy đua — đường nào tới trước thì thắng, đường kia thành no-op.
     */
    void reconcileWithMux(String versionId);
}
