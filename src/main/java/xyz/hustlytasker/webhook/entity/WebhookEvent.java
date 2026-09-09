package xyz.hustlytasker.webhook.entity;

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

    /**
     * F16 D8 — giá trị {@code provider} mà {@code ReviewPipelineServiceImpl.recordWebhook} ghi, và mà
     * sweep (d) của {@code ReviewUploadJanitor} lọc theo.
     *
     * <p><b>Vì sao là hằng dùng chung chứ không phải hai chuỗi rời.</b> Trước F16 chỉ có MộT chỗ ghi
     * cột này nên một hằng private là đủ. F16 D8 thêm một chỗ ĐỌC nó, và hai chuỗi {@code "mux"}
     * viết rời ở hai file là cách để một lỗi chính tả làm sweep (d) <b>im lặng không tìm thấy gì</b> —
     * không exception, không log lạ, chỉ là không bao giờ có webhook nào được phát lại.
     */
    public static final String PROVIDER_MUX = "mux";

    /** F17 (2026-09-09): provider thứ hai của sổ cái — webhook Paddle (Giai đoạn C). Cùng bảng, cùng sweep. */
    public static final String PROVIDER_PADDLE = "paddle";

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
