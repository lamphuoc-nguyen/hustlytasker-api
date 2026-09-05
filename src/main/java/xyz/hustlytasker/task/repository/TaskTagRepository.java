package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.entity.TaskTag;

import java.util.List;

/**
 * P8 Giai đoạn E — bảng nối {@code Task} ↔ {@code TagCategory}.
 *
 * <h2>⚠️ ĐỌC TRƯỚC KHI THÊM BẤT KỲ METHOD NÀO — E3 / {@code P8-6} / {@code N16}</h2>
 * {@code TaskTag} <b>không có {@code workspaceId} lẫn {@code profileId}</b>, nên nó không implement
 * {@code WorkspaceScopedEntity} và {@code WorkspaceScopedRepositoryTest} <b>KHÔNG soi file này</b>.
 * Một query rò dữ liệu xuyên workspace ở đây sẽ không làm test nào đỏ — lá chắn của dự án có một lỗ
 * đúng hình dạng bảng này, và luật dưới đây là thứ duy nhất đứng thay nó.
 *
 * <p><b>LUẬT:</b> {@code taskId} và {@code tagCategoryId} là hai chuỗi client điền tuỳ ý. Không method
 * nào ở đây được coi chúng là đã an toàn. Trục tenant phải được kẹp <b>trước</b> khi gọi xuống đây —
 * bằng {@code WorkspaceAccessService.verifyAccess} trên workspace đọc ra từ chính hàng {@code Task},
 * và bằng kiểm quyền sở hữu {@code TagCategory} theo {@code userId}. Cả hai đều nằm ở
 * {@code TagServiceImpl}; xem javadoc từng method ở đó để biết bước nào kẹp cái gì.
 *
 * <p>Method mới mà không mô tả được trục tenant của nó nằm ở đâu thì <b>không được thêm</b>.
 */
@Repository
public interface TaskTagRepository extends JpaRepository<TaskTag, String> {

    /**
     * E8 — tag hiện có của một task.
     *
     * <p><b>Trục tenant:</b> caller đã {@code verifyWorkspaceAccess} trên {@code Task.workspaceId}
     * của chính {@code taskId} này. Không có bước đó thì đây là một câu đọc mọi tag của mọi task
     * theo id — đúng lỗ mà hệ cũ đã phải vá ("AUDIT R1 — HIGH fix #19", {@code tag-actions.ts:188-196}:
     * trước đó chỉ kiểm có session, nên bất kỳ ai đăng nhập cũng đọc được tag của bất kỳ task nào).
     */
    List<TaskTag> findByTaskId(String taskId);

    /**
     * E8 — nửa {@code deleteMany} của {@code deleteMany + createMany} (D7).
     *
     * <p><b>Trục tenant:</b> y như trên — caller đã verify workspace của {@code taskId}. Câu này xoá
     * theo MỘT task nên nó không thể chạm task khác, nhưng nó vẫn xoá theo một id client gửi lên, nên
     * bước verify là bắt buộc chứ không phải phòng xa.
     */
    @Modifying
    @Query("DELETE FROM TaskTag tt WHERE tt.taskId = :taskId")
    void deleteByTaskId(@Param("taskId") String taskId);
}
