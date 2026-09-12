package xyz.hustlytasker.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import xyz.hustlytasker.common.entity.BaseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bố cục panel widget trang Dashboard của MỘT người dùng — đối chiếu {@code V23__user_dashboard_layout.sql}.
 *
 * <p><b>Không có dòng ≠ bố cục rỗng.</b> Không có dòng nghĩa là user chưa từng kéo/đổi widget nào, và giao diện dùng
 * bố cục mặc định của nó (mọi widget, thứ tự gốc). Còn {@code widgets = []} là user đã CHỦ ĐỘNG tắt hết — hai trạng
 * thái này phải đọc khác nhau, nên response trả {@code widgets = null} cho trường hợp đầu.
 *
 * <p>Ghi luôn đi qua {@code UserDashboardLayoutRepository.upsert}, không qua {@code save}: khoá chính là
 * {@code userId} tự gán, và lượt lưu ĐẦU TIÊN từ hai tab cùng lúc sẽ va khoá chính nếu đi đường tra-rồi-insert.
 */
@Entity
@Table(name = "\"UserDashboardLayout\"", schema = "public")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserDashboardLayout extends BaseEntity {

    /** Khoá chính VÀ khoá ngoại sang {@code User} — một dòng cho mỗi user. */
    @Id
    @Column(name = "\"userId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String userId;

    /** Id widget đang bật, theo đúng thứ tự hiển thị. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "widgets", nullable = false, columnDefinition = "jsonb")
    private List<String> widgets;

    /** Id widget → {@code "compact"} | {@code "expanded"}. Vắng mặt = {@code "comfortable"}. */
    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"sizePresets\"", nullable = false, columnDefinition = "jsonb")
    private Map<String, String> sizePresets = new LinkedHashMap<>();
}
