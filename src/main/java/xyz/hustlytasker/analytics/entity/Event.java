package xyz.hustlytasker.analytics.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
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
 * P4 Giai đoạn F — một sự kiện đo lường (click, xem trang, …).
 *
 * <p>Bảng đã có DDL từ {@code V1__baseline.sql:740}; F <b>không</b> tạo bảng. Thứ F đổi là FK:
 * {@code Event_sessionId_fkey} nay trỏ sang {@code "AnalyticsSession"} chứ không còn {@code "Session"}
 * ({@code V15}, Giai đoạn G) — nên xoá một phiên <b>đăng nhập</b> không còn xoá được sự kiện nào.
 *
 * <h2>⚠️ Đường ghi của hệ cũ ĐÃ BỊ XOÁ, và bảng này gần như trống (`P4-28`)</h2>
 * {@code trackEvent} bị gỡ ngày 2026-07-30 theo quyết định của chủ dự án ({@code tracking-actions.ts},
 * khối chú thích {@code [AUDIT SWEEP-2026-07-30]}) vì nó là <b>mã chết không có cổng xác thực nào</b>.
 * Kiểm trên Neon 2026-09-06: <b>14 hàng</b>, tất cả {@code eventType = 'PAGE_VIEW'}, tất cả trong một
 * cửa sổ <b>12 phút</b> ngày 2026-03-10, tất cả {@code userId IS NULL}. Nghĩa là phễu đo lường này
 * chưa từng hoạt động thật.
 *
 * <p>Hệ quả cho bản port: {@code Q-P4-3} = (a) nên F <b>có</b> chạy, nhưng nó KHÔNG phải một lượt
 * "giữ nguyên hành vi người dùng" — không có hành vi nào để giữ. Chính hệ cũ đã viết sẵn yêu cầu cho
 * đường ghi mới: <i>"phải viết đường ghi MỚI có cổng phiên + rate-limit, chứ đừng phục hồi hàm cũ"</i>.
 * Bản port làm đúng thế ({@code F4}).
 *
 * <h2>⚠️ {@code metadata} là {@code jsonb} và 100% hàng hiện có mang JSON scalar {@code null}</h2>
 * Không phải SQL {@code NULL} — là giá trị JSON {@code null}
 * ({@code SELECT jsonb_typeof(metadata) ... → 'null' × 14}). Đo trên Neon trước lần ghi đầu, đúng bài
 * học {@code P8-13}. Hệ quả cụ thể: field Java là {@code String} nên một hàng cũ đọc lên cho chuỗi
 * bốn ký tự {@code "null"}, KHÔNG phải {@code null} — bất kỳ ai viết {@code if (metadata != null)} ở
 * đường đọc sẽ sai với đúng 14 hàng đó. Đường ghi của P4 chỉ ghi <b>object</b> hoặc SQL {@code NULL},
 * không bao giờ ghi scalar.
 *
 * <p><b>Không đường đọc nào của P4 trả {@code metadata} ra ngoài</b> ({@code getRecentEventLogs} của
 * hệ cũ cũng không). Đó là lá chắn chính của {@code H3}: cột này do client khai tự do, nên cách an
 * toàn nhất là nó không bao giờ chảy ngược ra một response. Thêm một đường đọc nó là một quyết định
 * riêng, không phải một tiện ích.
 *
 * <h2>{@code userId} nullable với FK {@code ON DELETE SET NULL}</h2>
 * Theo baseline. Đường ghi của bản port <b>luôn</b> điền nó (endpoint đòi đăng nhập), khác hệ cũ —
 * nơi cả 14 hàng đều {@code NULL} vì {@code trackEvent} không có cổng xác thực.
 */
@Entity
@Table(name = "\"Event\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Event {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    /** FK → {@code "AnalyticsSession"(id)} sau {@code V15}. {@code NOT NULL} theo baseline. */
    @Column(name = "\"sessionId\"", nullable = false, columnDefinition = "text")
    private String sessionId;

    @Column(name = "\"userId\"", columnDefinition = "text")
    private String userId;

    /** {@code PAGE_VIEW}/{@code BUTTON_CLICK}/{@code REVISION}/{@code ERROR}/… — chuỗi tự do. */
    @Column(name = "\"eventType\"", nullable = false, columnDefinition = "text")
    private String eventType;

    /** Bối cảnh: hệ cũ ghi đường dẫn trang ({@code /legacy-mar-2026/admin/queue}, …). */
    @Column(name = "\"featureName\"", nullable = false, columnDefinition = "text")
    private String featureName;

    /** jsonb — xem javadoc lớp. Chỉ ghi object hoặc SQL {@code NULL}; không đường đọc nào trả nó. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", columnDefinition = "jsonb")
    private String metadata;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
