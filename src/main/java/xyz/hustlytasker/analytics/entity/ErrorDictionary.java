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
 * P4 Giai đoạn D ({@code D1}) — từ điển mã lỗi. Bảng đã có sẵn từ
 * {@code V1__baseline.sql:706}; Giai đoạn D không tạo bảng và không thêm cột nào.
 *
 * <h2>⚠️ BẢNG NÀY LÀ TOÀN CỤC — không {@code workspaceId}, không {@code profileId}</h2>
 * Không phải "thiếu trục tenant như {@link UserPresence}" (bảng đó ít nhất còn suy ra được tenant
 * sau một JOIN sang {@code User.profileId}); ở đây <b>không có trục nào để mà JOIN</b>. Hệ cũ ghi
 * điều này thành hai danh sách tường minh trong
 * {@code prisma-workspace.ts}: {@code ErrorDictionary} nằm trong CẢ {@code bypassModels} (không
 * chèn {@code workspaceId} vào {@code where}) lẫn {@code noProfileModels} (không có cột
 * {@code profileId}). Mọi tenant đọc CÙNG một từ điển — đó là thiết kế, không phải lỗ hổng
 * ({@code P4-20}).
 *
 * <p><b>Hệ quả cho người viết code sau:</b> một câu đọc trên bảng này <b>không cần</b> và
 * <b>không thể</b> lọc theo tenant. Đừng thêm tham số {@code workspaceId} vào
 * {@code ErrorDictionaryRepository} để "cho an toàn" — nó sẽ không khớp cột nào. Ngược lại, đừng
 * bao giờ trả nội dung bảng này ra như thể nó là dữ liệu của một workspace: nó là dữ liệu chung.
 *
 * <h2>Chỉ ĐỌC trong P4</h2>
 * Không màn hình nào của hệ cũ tạo/sửa/xoá từ điển — {@code grep errorDictionary} trên toàn bộ mã
 * nguồn hệ cũ trả về đúng MỘT lượt đọc ({@code analytics-actions.getUserErrorDetails}) cộng hai dòng
 * khai báo scoping ở trên. Từ điển được nạp bằng tay/seed. Vì thế
 * {@code ErrorDictionaryRepository} không có method ghi nào, cùng kỷ luật
 * {@code ErrorLogRepository} của F13.
 *
 * <p>{@code severity} và {@code penalty} được map cho đủ bảng nhưng <b>P4 không đọc tới</b>: điểm
 * phạt đã được gộp sẵn vào {@code ErrorLog.calculatedScore} lúc ghi (xem javadoc
 * {@code payroll.entity.ErrorLog}), nên tính lại từ hai cột này sẽ ra một con số thứ hai cho cùng
 * một khái niệm.
 *
 * <p>KHÔNG extend {@code BaseEntity}: bảng có {@code createdAt} + {@code updatedAt} nhưng
 * {@code id} là {@code text} do hệ cũ sinh (cuid), không phải chuỗi do {@code BaseEntity} quản lý —
 * cùng lý do {@code payroll.entity.ErrorLog} cũng đứng riêng.
 */
@Entity
@Table(name = "\"ErrorDictionary\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ErrorDictionary {

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    /** Mã lỗi hiển thị cho người dùng, {@code UNIQUE} ({@code V1:2720}). Khoá sắp xếp cuối cùng của {@code D2b}. */
    @Column(name = "code", nullable = false, columnDefinition = "text")
    private String code;

    @Column(name = "description", nullable = false, columnDefinition = "text")
    private String description;

    /** Map cho đủ bảng — P4 KHÔNG đọc, xem javadoc lớp. */
    @Column(name = "severity", nullable = false)
    private Integer severity;

    /** Map cho đủ bảng — P4 KHÔNG đọc, xem javadoc lớp. */
    @Column(name = "penalty", nullable = false)
    private Integer penalty;

    @Column(name = "\"isActive\"", nullable = false)
    private Boolean isActive;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;
}
