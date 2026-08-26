package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.WebhookEvent;

import java.time.LocalDateTime;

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
     * Đóng dấu đã xử lý (#49). Điều kiện {@code processedAt IS NULL} biến nó thành CAS: hai luồng
     * cùng xử lý một sự kiện thì chỉ một cái nhận được {@code 1}.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE WebhookEvent e SET e.processedAt = :processedAt WHERE e.id = :id AND e.processedAt IS NULL")
    int markProcessed(@Param("id") String id, @Param("processedAt") LocalDateTime processedAt);
}
