package xyz.hustlytasker.task.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * P8 Giai đoạn E — bảng nối {@code Task} ↔ {@link TagCategory}.
 *
 * <h2>⚠️ E3 / {@code P8-6} / {@code N16} — bảng này KHÔNG có trục tenant, và lá chắn không che nó</h2>
 * {@code TaskTag} chỉ có {@code id}, {@code taskId}, {@code tagCategoryId}
 * ({@code V1__baseline.sql:1638}). Không {@code workspaceId}, không {@code profileId}. Hệ quả cụ thể:
 * nó <b>không thể</b> implement {@code WorkspaceScopedEntity}, nên
 * {@code WorkspaceScopedRepositoryTest} — thứ bắt mọi query nhiều dòng phải lọc {@code workspaceId} —
 * <b>không soi repository của nó</b>. Không có test nào sẽ đỏ nếu ai đó viết một query rò dữ liệu
 * xuyên workspace ở đây.
 *
 * <p><b>Luật thay cho lá chắn, và nó chỉ tồn tại dưới dạng javadoc này:</b> mọi query trên
 * {@code TaskTag} trả về nhiều dòng PHẢI lấy trục tenant bằng cách <b>join qua {@code Task}</b>
 * (có {@code workspaceId}) <b>hoặc qua {@link TagCategory}</b> (có {@code workspaceId} +
 * {@code userId}). Không bao giờ được lọc chỉ bằng {@code taskId} hay {@code tagCategoryId} thô đến
 * thẳng từ client — hai id đó là thứ kẻ tấn công điền tuỳ ý.
 *
 * <p>Xem {@code TaskTagRepository} — mọi câu ở đó đều tuân luật này và có ghi lý do tại chỗ.
 *
 * <h2>Hai ràng buộc của schema mà code phải biết</h2>
 * <ul>
 *   <li><b>UNIQUE {@code (taskId, tagCategoryId)}</b> ({@code V1:3441}). Nên
 *       {@code setTaskTags} phải <b>khử trùng lặp</b> danh sách id nhận từ client trước khi ghi —
 *       client gửi cùng một tag hai lần sẽ làm cả lượt ghi ném lỗi ràng buộc, không phải bỏ qua.</li>
 *   <li><b>Cả hai FK đều {@code ON DELETE CASCADE}</b> ({@code V1:4558}, {@code V1:4566}). Xoá một
 *       {@code TagCategory} tự dọn sạch mọi {@code TaskTag} của nó, và xoá một {@code Task} cũng
 *       vậy — nên {@code deleteTag} KHÔNG cần xoá tay, và không được coi đó là điều hiển nhiên:
 *       ba bảng khác của dự án ({@code Workspace}, {@code Task}, {@code Client} trỏ tới
 *       {@code Profile}) là {@code SET NULL} chứ không cascade, đúng cái bẫy {@code P6-2} đã đo.</li>
 * </ul>
 */
@Entity
@Table(name = "\"TaskTag\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskTag {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"taskId\"", nullable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"tagCategoryId\"", nullable = false, columnDefinition = "text")
    private String tagCategoryId;
}
