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
 * P4 Giai đoạn B — một hàng cho mỗi user, ghi đè liên tục bởi heartbeat 30 giây một lần.
 *
 * <p>Bảng đã có sẵn trong {@code V1__baseline.sql:1709} với đúng <b>ba</b> cột; entity này không tạo
 * bảng mới và P4 không thêm cột nào.
 *
 * <h2>Khoá chính là {@code userId}, không phải một {@code id} riêng</h2>
 * Đó là DDL của baseline (hệ cũ dùng {@code upsert where userId}), nên "tạo mới" và "cập nhật" là
 * cùng một thao tác {@code save()}. Không có sinh id, không có bản ghi thứ hai cho cùng một người.
 *
 * <h2>⚠️ {@code status} là {@code String}, KHÔNG phải enum Java</h2>
 * Cột trên Postgres là {@code text} có {@code DEFAULT 'OFFLINE'}. Ràng buộc thường trực của repo:
 * {@code @JdbcTypeCode(SqlTypes.NAMED_ENUM)} đặt trên một field {@code String} ném NPE lúc boot và
 * làm đỏ <b>toàn bộ</b> suite cùng một lỗi. Muốn enum Postgres thì Java phải là enum thật — ở đây
 * không cần, vì tập giá trị được kẹp ở tầng service ({@link PresenceStatus}) chứ không ở tầng DB.
 *
 * <h2>⚠️ Giá trị {@code OFFLINE} tồn tại trong DB nhưng không đường nào GHI nó</h2>
 * {@code OFFLINE} và {@code BUSY} là hai <b>dead state</b> — chính state diagram của P4 tự thú rằng
 * không UI nào gửi chúng ({@code P4-5}, quyết định {@code D3}: không build). {@code OFFLINE} vẫn là
 * {@code DEFAULT} của cột nên một hàng chèn thiếu {@code status} sẽ mang giá trị đó; đường ghi của
 * P4 luôn set {@code status} tường minh nên mặc định này không bao giờ được đọc tới. <b>Đừng thêm
 * CHECK constraint loại bỏ {@code OFFLINE}</b> — cột đang lấy nó làm mặc định.
 *
 * <h2>⚠️ Quá 5 phút KHÔNG có transition nào</h2>
 * Một người tắt máy ba ngày vẫn mang {@code status = ONLINE} trong bảng; họ chỉ bị <b>lọc khỏi danh
 * sách</b> bởi cửa sổ 5 phút lúc đọc. Đây là hành vi hệ cũ và diagram ghi rõ; <b>không được "sửa cho
 * hợp lý" bằng một cron</b> quét toàn bảng (mục {@code B8}).
 *
 * <h2>⚠️ Bảng này KHÔNG có trục tenant</h2>
 * Không {@code workspaceId}, không {@code profileId} — xem javadoc
 * {@code UserPresenceRepository} trước khi viết bất kỳ câu đọc nào.
 */
@Entity
@Table(name = "\"UserPresence\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserPresence {

    @Id
    @Column(name = "\"userId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "status", nullable = false, columnDefinition = "text")
    private String status;

    @Column(name = "\"lastHeartbeat\"", nullable = false)
    private LocalDateTime lastHeartbeat;
}
