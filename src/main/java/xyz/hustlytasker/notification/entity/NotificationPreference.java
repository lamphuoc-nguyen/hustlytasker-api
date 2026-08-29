package xyz.hustlytasker.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import xyz.hustlytasker.common.entity.BaseEntity;

/**
 * F12 — tuỳ chọn nhận email thông báo của MỘT người dùng. Đối chiếu {@code V1__baseline.sql:952}. Bảng có sẵn
 * từ baseline, chưa từng có code Java nào map trước F12 (cùng hoàn cảnh {@code AuditLog} của F11).
 *
 * <p><b>Một dòng cho mỗi user, ràng buộc UNIQUE ở DB</b> ({@code NotificationPreference_userId_key}). KHÔNG có
 * dòng nghĩa là user chưa từng đụng vào trang cài đặt — và mặc định lúc đó KHÔNG phải "không nhận email" mà là
 * đúng default của cột trong schema: {@code emailEnabled = true}, {@code emailDigestMode = REALTIME}, không có
 * giờ im lặng. Cổng email phải tự dựng giá trị mặc định đó khi {@code findByUserId} trả rỗng, chứ không được
 * hiểu "không có preference" thành "bị tắt" — đọc nhầm chiều này làm cả hệ thống im lặng với mọi user chưa
 * từng vào trang cài đặt.
 *
 * <p><b>{@code quietHoursStart}/{@code quietHoursEnd} là GIỜ trong ngày 0-23, nullable, KHÔNG phải timestamp.</b>
 * Cả hai null = không có giờ im lặng. Diagram không vẽ múi giờ ở đâu cả, cũng không có cột timezone nào trong
 * bảng — nên việc so sánh giờ hiện tại theo múi nào là câu hỏi CHƯA trả lời, để lại cho Giai đoạn C khi
 * {@code isInQuietHours} được viết, chứ không đoán ở đây. Bảng cũng không cấm {@code start > end} (khoảng
 * vắt qua nửa đêm, ví dụ 22→7) — đó là trường hợp hợp lệ, không phải dữ liệu hỏng.
 *
 * <p><b>KHÔNG implements WorkspaceScopedEntity</b> — cùng lý do {@link Notification}: preference thuộc về một
 * NGƯỜI, bảng không có cột {@code workspaceId}, và {@code WorkspaceScopedRepositoryTest} lọc theo chính
 * interface đó nên repository này tự động nằm ngoài phạm vi quét.
 *
 * <p>Extends {@link BaseEntity} (khác {@link Notification}) vì bảng này CÓ cả {@code createdAt} lẫn
 * {@code updatedAt} — {@code updatedAt} là {@code NOT NULL} không default, nên phải để
 * {@code AuditingEntityListener} điền chứ không được bỏ trống.
 */
@Entity
@Table(name = "\"NotificationPreference\"", schema = "public")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NotificationPreference extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    /** UNIQUE ở DB — một dòng cho mỗi user. Khoá thô, không {@code @OneToOne} sang module {@code user}. */
    @Column(name = "\"userId\"", nullable = false, unique = true, columnDefinition = "text")
    private String userId;

    @Builder.Default
    @Column(name = "\"emailEnabled\"", nullable = false)
    private boolean emailEnabled = true;

    /** Một trong {@link EmailDigestMode#VALID}. Cột {@code text} tự do — xem javadoc {@link EmailDigestMode}. */
    @Builder.Default
    @Column(name = "\"emailDigestMode\"", nullable = false, columnDefinition = "text")
    private String emailDigestMode = EmailDigestMode.REALTIME;

    /** Giờ 0-23, null = không có giờ im lặng. Xem javadoc class. */
    @Column(name = "\"quietHoursStart\"")
    private Integer quietHoursStart;

    /** Giờ 0-23, null = không có giờ im lặng. Xem javadoc class. */
    @Column(name = "\"quietHoursEnd\"")
    private Integer quietHoursEnd;
}
