package xyz.hustlytasker.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/**
 * Sổ cái webhook đến (V1__baseline.sql:1715-1723). F06 là code đầu tiên trong dự án dùng bảng này, nên
 * module {@code review} sở hữu nó (nguyên tắc A1 của F05: module chỉ GHI vào bảng nó sở hữu).
 *
 * <p><b>{@code id} do nhà cung cấp cấp, KHÔNG phải UUID tự sinh.</b> Đây chính là cơ chế chống xử lý
 * trùng: Mux retry webhook khi không nhận được 200, và mỗi lần retry mang lại đúng {@code id} cũ, nên
 * insert lần hai va PRIMARY KEY ⇒ ack rồi thôi, không refire (message #42 của sequence).
 *
 * <p>{@code processedAt} là chốt thứ hai, ở tầng xử lý thay vì tầng nhận: listener đọc thấy đã có
 * {@code processedAt} thì skip (#46), và set nó khi xong (#49).
 *
 * <p>{@code provider} là cột {@code text} tự do (đã kiểm) — chứa {@code "mux"} được ngay, không cần enum mới.
 */
@Entity
@Table(name = "\"WebhookEvent\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WebhookEvent {

    // Không @GeneratedValue: id là id sự kiện của nhà cung cấp — xem javadoc class.
    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "provider", nullable = false, columnDefinition = "text")
    private String provider;

    @Column(name = "type", nullable = false, columnDefinition = "text")
    private String type;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "\"processedAt\"")
    private LocalDateTime processedAt;

    @Column(name = "\"receivedAt\"", nullable = false, updatable = false)
    private LocalDateTime receivedAt;
}
