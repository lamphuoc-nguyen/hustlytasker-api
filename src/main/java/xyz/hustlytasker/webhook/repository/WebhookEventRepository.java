package xyz.hustlytasker.webhook.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.webhook.entity.WebhookEvent;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface WebhookEventRepository extends JpaRepository<WebhookEvent, String> {

    /**
     * Ghi sổ webhook, TRÙNG THÌ BỎ QUA (#42).
     *
     * <p>Dùng SQL thuần với {@code ON CONFLICT DO NOTHING} thay vì {@code save()}: {@code save()} trên
     * entity có id sẵn sẽ đọc trước rồi mới ghi, và khoảng giữa hai bước đó là chỗ hai lần retry của
     * Mux chen vào được — một cái sẽ nổ {@code DataIntegrityViolationException} và làm hỏng cả
     * transaction. {@code ON CONFLICT} đẩy việc phân xử xuống DB, nơi nó thật sự atomic.
     *
     * <p>Giá trị trả về là câu trả lời cho "đây có phải lần đầu thấy sự kiện này không":
     * {@code 1} = lần đầu, phải xử lý; {@code 0} = đã có rồi, ack và đứng yên.
     *
     * <p>{@code CAST(:payload AS jsonb)} là bắt buộc — cột là {@code jsonb}, tham số là chuỗi.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO public."WebhookEvent" (id, provider, type, payload, "receivedAt")
            VALUES (:id, :provider, :type, CAST(:payload AS jsonb), :receivedAt)
            ON CONFLICT (id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") String id,
                       @Param("provider") String provider,
                       @Param("type") String type,
                       @Param("payload") String payload,
                       @Param("receivedAt") LocalDateTime receivedAt);

    /**
     * N72 (E2E_BILLING_FIX_CHECKLIST B4) — nạp dòng sổ và GIỮ khoá tới hết transaction: hai lượt áp cùng một sự kiện (sweep
     * phát lại trong khi listener đầu còn chạy) xếp hàng, lượt sau đọc {@code processedAt} đã commit và dừng. Hiện chỉ
     * {@code BillingWebhookServiceImpl.applyWebhook} dùng; Mux vẫn đi {@code findById}.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM WebhookEvent e WHERE e.id = :id")
    java.util.Optional<WebhookEvent> findByIdForUpdate(@Param("id") String id);

    /**
     * Đóng dấu đã xử lý (#49). Điều kiện {@code processedAt IS NULL} biến nó thành CAS: hai luồng
     * cùng xử lý một sự kiện thì chỉ một cái nhận được {@code 1}.
     */
    // F17 F (2026-09-09): flushAutomatically = true là BẮT BUỘC, không phải tuỳ chọn. clearAutomatically vứt cả action
    // queue của persistence context; không flush trước thì mọi save() chưa flush của handler (PlanSubscription
    // ACTIVE, SubscriptionEvent, GatewayTransaction) biến mất IM LẶNG trong khi dòng sổ vẫn được đóng dấu processedAt
    // — webhook "đã xử lý" mà thuê bao không đổi. BillingLifecycleIntegrationTest bắt được (6/18 đỏ); review
    // đã né bằng saveAndFlush tại chỗ (ReviewPipelineServiceImpl:293), nhưng bẫy phải đóng ở đây, một lần cho mọi provider.
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE WebhookEvent e SET e.processedAt = :processedAt WHERE e.id = :id AND e.processedAt IS NULL")
    int markProcessed(@Param("id") String id, @Param("processedAt") LocalDateTime processedAt);

    // ---- F16 D8 — sweep (d) của janitor: re-enqueue webhook chưa xử lý ---------------------------
    //
    // Trước hai câu này, repository chỉ có `insertIfAbsent` + `markProcessed` và KHÔNG có query nào
    // đọc `processedAt IS NULL`. Hệ quả, nói thẳng: nếu listener `MuxWebhookReceivedEvent` hỏng, dòng
    // sổ cái nằm lại với `processedAt = NULL` VĨNH VIỄN và không có gì thử lại. Chính msg#49 của
    // diagram cũng dựa vào sweep này ("send lỗi chỉ log — vẫn trả 200, janitor (d) sẽ re-enqueue").
    //
    // CẢ HAI câu lọc `provider = :provider` — LỖ HỔNG CỦA THIẾT KẾ CŨ ĐƯỢC VÁ Ở ĐÂY, không kế thừa.
    // Diagram bỏ vế này vì Mux là provider duy nhất nó vẽ, nhưng cột `provider` có thật và
    // `CalendarWebhookRoute` (D10, không build) sẽ ghi vào đúng bảng này nếu ai đó build nó sau. Thiếu
    // vế lọc, một sự kiện calendar sẽ bị đẩy vào handler của Mux. Giá của vế này là một vị ngữ.

    /**
     * F16 D8 — sự kiện đã ghi sổ nhưng chưa xử lý, nằm trong cửa sổ [{@code notAfter}, {@code notBefore}].
     *
     * <p><b>Cận trên ({@code receivedAt < :notAfter}, mặc định "cũ hơn 1 giờ") không phải trang trí:</b>
     * đường bình thường xử lý một webhook trong vài giây, nên mọi dòng chưa xử lý mà mới đến vài phút
     * rất có thể ĐANG được listener chạy dở. Re-enqueue chúng là tự tạo ra việc trùng — vô hại nhờ CAS
     * {@link #markProcessed}, nhưng vô ích và làm log nhiễu.
     *
     * <p><b>Cận dưới ({@code receivedAt >= :notBefore}, mặc định "trong 7 ngày") là chỗ diagram DỪNG,
     * và là chỗ F16 thêm một cái đèn:</b> dòng già hơn cận dưới không còn được thử lại — xem
     * {@link #findPermanentlyUnprocessed}, thứ tồn tại để những dòng đó KÊU LÊN thay vì lặng lẽ biến
     * mất khỏi mọi truy vấn.
     */
    @Query("SELECT e FROM WebhookEvent e " +
            "WHERE e.provider = :provider AND e.processedAt IS NULL " +
            "AND e.receivedAt < :notAfter AND e.receivedAt >= :notBefore " +
            "ORDER BY e.receivedAt ASC")
    List<WebhookEvent> findUnprocessedInWindow(@Param("provider") String provider,
                                               @Param("notAfter") LocalDateTime notAfter,
                                               @Param("notBefore") LocalDateTime notBefore);

    /**
     * F16 D8 — thư chết: sự kiện quá cửa sổ re-enqueue mà vẫn chưa xử lý.
     *
     * <p>Diagram đơn giản là thôi gửi lại. Điều đó biến một sự kiện HỎNG thành một sự kiện VÔ HÌNH —
     * không truy vấn nào của dự án còn nhìn thấy nó. Xoá thì tệ hơn (huỷ luôn bằng chứng), nên sweep
     * chỉ log {@code WARN} kèm id và <b>để nguyên dòng</b>. Đây cũng là cơ chế sinh bằng chứng cho
     * OPEN_ITEMS H19 ("không có retry framework"): ngày nào WARN này xuất hiện thật là ngày câu hỏi
     * retry có dữ liệu để trả lời.
     *
     * <p>Trần {@code Pageable} do caller truyền: một sự cố kéo dài có thể để lại hàng nghìn dòng, và
     * log một lượt quét không được phép nổ thành hàng nghìn dòng WARN.
     */
    @Query("SELECT e FROM WebhookEvent e " +
            "WHERE e.provider = :provider AND e.processedAt IS NULL AND e.receivedAt < :notBefore " +
            "ORDER BY e.receivedAt ASC")
    List<WebhookEvent> findPermanentlyUnprocessed(@Param("provider") String provider,
                                                  @Param("notBefore") LocalDateTime notBefore,
                                                  org.springframework.data.domain.Pageable pageable);
}
