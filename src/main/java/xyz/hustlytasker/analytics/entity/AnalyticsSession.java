package xyz.hustlytasker.analytics.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * P4 Giai đoạn G — phiên PHÂN TÍCH (một lượt duyệt của một trình duyệt), tách hẳn khỏi phiên ĐĂNG
 * NHẬP của {@code auth}.
 *
 * <h2>Đây là bảng DUY NHẤT P4 tạo mới ({@code V15__analytics_session_split.sql})</h2>
 * Bốn bảng còn lại của P4 ({@code UserPresence}, {@code Event}, {@code ErrorDictionary} — V86 xoá ở round E —,
 * {@code PerformanceMetric}) đã có DDL từ {@code V1__baseline.sql}. Bảng này tồn tại không phải vì
 * thiếu một bảng mà vì {@code "Session"} đang mang <b>hai nghĩa</b>: baseline định nghĩa nó là phiên
 * phân tích, rồi F01 {@code ALTER} chính nó thành bảng refresh token. Đọc phần đầu của
 * {@code V15} cho toàn bộ lý lẽ; ở đây chỉ nhắc hậu quả đã gỡ được: {@code Event.sessionId} từng
 * {@code ON DELETE CASCADE} về {@code "Session"}, nên một lệnh dọn phiên đăng nhập hết hạn sẽ xoá
 * sạch lịch sử đo lường mà người viết lệnh đó không hề biết.
 *
 * <h2>⚠️ Trục tenant là {@code profileId}, KHÔNG phải {@code workspaceId}</h2>
 * Bảng gốc có cột {@code workspaceId} và bản này cố ý <b>không</b> có. Lý do đo được: không đường ghi
 * nào của hệ cũ từng điền cột đó ({@code pingHeartbeat} tạo hàng với đúng
 * id/userId/ipAddress/countryCode/city/startTime), nên nó {@code NULL} ở 100% số hàng — và
 * {@code getSessionTrends} lại lọc {@code session.workspace.profileId}, tức biểu đồ phiên truy cập
 * của hệ cũ <b>luôn rỗng từ ngày đầu</b> ({@code P4-26}). Bên GHI của bản port biết {@code profileId}
 * (claim {@code activeProfileId} trong JWT) chứ không biết workspace nào; bên ĐỌC cũng scope theo
 * profile. Tiền lệ nguyên văn: {@code V14__auditlog_profileid.sql}.
 *
 * <p>{@code profileId} <b>nullable</b>: một người chưa chọn profile vẫn gửi được nhịp tim (Giai đoạn
 * B cho phép). Phía đọc <b>fail closed</b> — hàng {@code profileId IS NULL} không rơi vào kết quả của
 * bất kỳ profile nào.
 *
 * <h2>⚠️ Bảng này KHÔNG implement {@code WorkspaceScopedEntity}</h2>
 * Vì nó không có {@code workspaceId} để mà lọc. Nghĩa là {@code WorkspaceScopedRepositoryTest}
 * <b>không soi</b> {@code AnalyticsSessionRepository} — cùng hình dạng {@code UserPresence}
 * ({@code P4-4}) và {@code TaskTag} ({@code P8-6}). Lá chắn thay thế là javadoc luật trên repository
 * + test IDOR riêng ở {@code TrackingIntegrationTest}. Đừng gỡ chúng.
 *
 * <h2>{@code id} do CLIENT cấp, và đó là một bề mặt tấn công phải canh</h2>
 * Hệ cũ đặt cookie {@code tracking_session_id} (UUID, 30 phút, {@code middleware.ts:151}) rồi
 * {@code upsert where id = trackingId}. Bản port giữ nguyên hình dạng đó — client gửi id trong thân
 * request — nên KHÔNG {@code @GeneratedValue}. Hệ quả bảo mật và cách chặn: xem
 * {@code PresenceServiceImpl.upsertAnalyticsSession} ({@code P4-27}).
 *
 * <h2>{@code countryCode} / {@code city} hiện KHÔNG có writer</h2>
 * Cột tồn tại (baseline có, và một ngày nào đó có nguồn GeoIP thì đây là chỗ chứa), nhưng bản port
 * <b>không ghi</b> chúng: nguồn duy nhất khả dụng là header {@code x-client-country}/
 * {@code x-client-city} do nền tảng cũ đặt, mà Caddy trong triển khai này không đặt — nghĩa là giá
 * trị sẽ hoàn toàn do người gọi tự khai, chảy thẳng vào một bảng dùng để truy vết. Đó chính là lỗ
 * {@code AUDIT HT-002} của hệ cũ, chỉ đổi tên cột. Ghi nợ ở {@code OPEN_ITEMS} (nguồn GeoIP là một
 * quyết định sản phẩm + dữ liệu cá nhân, không phải một dòng code).
 */
@Entity
@Table(name = "\"AnalyticsSession\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AnalyticsSession {

    /** UUID do client cấp — xem javadoc lớp. Không {@code @GeneratedValue}. */
    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", columnDefinition = "text")
    private String userId;

    /** Trục tenant — xem javadoc lớp. Nullable có chủ đích. */
    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    /**
     * Suy ra từ request ở phía server ({@code IpUtil.extractClientIp}), KHÔNG lấy từ thân request.
     * Hệ cũ từng đọc header {@code x-client-ip} — một header không nền tảng nào đặt và không ai ghi
     * đè, tức do người gọi tự khai — rồi ghi thẳng vào đây ({@code AUDIT HT-002}).
     */
    @Column(name = "\"ipAddress\"", columnDefinition = "text")
    private String ipAddress;

    /** Chưa writer nào điền — xem javadoc lớp. */
    @Column(name = "\"countryCode\"", columnDefinition = "text")
    private String countryCode;

    /** Chưa writer nào điền — xem javadoc lớp. */
    @Column(name = "city", columnDefinition = "text")
    private String city;

    /** Chưa writer nào điền. Baseline có cột; không đường ghi nào của hệ cũ đặt nó. */
    @Column(name = "timezone", columnDefinition = "text")
    private String timezone;

    @Column(name = "\"userAgent\"", columnDefinition = "text")
    private String userAgent;

    @Column(name = "\"startTime\"", nullable = false)
    private LocalDateTime startTime;

    /** Nhịp tim gần nhất của phiên — hệ cũ {@code update: { endTime: new Date() }}. */
    @Column(name = "\"endTime\"")
    private LocalDateTime endTime;

    /**
     * {@code endTime - startTime}, tính lại mỗi lượt nhịp tim.
     *
     * <p>Hệ cũ để trống với ghi chú <i>"could calculate durationSec here but better done dynamically
     * or in cron"</i> — tức cột này {@code NULL} ở mọi hàng. Bản port điền nó vì phép tính là định
     * nghĩa hiển nhiên của chính cột đó (không phát minh khái niệm nào: schema đã có chỗ chứa) và vì
     * một cron quét toàn bảng chỉ để trừ hai cột đã có sẵn là chi phí không đổi lấy gì.
     */
    @Column(name = "\"durationSec\"")
    private Integer durationSec;
}
