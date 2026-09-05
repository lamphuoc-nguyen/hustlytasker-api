package xyz.hustlytasker.task.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

/**
 * P8 Giai đoạn E — thư viện tag của MỘT người dùng trong MỘT workspace.
 *
 * <h2>E5 — vì sao bảng này thuộc module {@code task}, không phải {@code tenant}</h2>
 * Câu hỏi có thật: {@code TagCategory} mang cả {@code workspaceId} lẫn {@code profileId} (nghiêng về
 * {@code tenant}), nhưng {@link TaskTag} lại gắn vào {@code Task} (nghiêng về {@code task}). Quyết
 * định <b>trước khi viết dòng nào</b>, đúng yêu cầu mục E5, và chọn {@code task} vì:
 *
 * <ul>
 *   <li><b>Không mở cạnh phụ thuộc mới nào.</b> {@code task} đã khai {@code tenant::service} (để gọi
 *       {@code WorkspaceAccessService.verifyAccess}), {@code tenant::repository} và
 *       {@code user::entity}. Đặt cả hai bảng ở đây thì E xong mà {@code package-info} không đổi một
 *       dòng. Ngược lại, để {@code TagCategory} ở {@code tenant} sẽ bắt {@code tenant} sở hữu một
 *       bảng mà chỉ {@code task} dùng, và mọi lượt GHI tag phải đi vòng qua một service của
 *       {@code tenant} — thêm một lớp gián tiếp không đổi lại điều gì.</li>
 *   <li><b>{@code setTaskTags} phải đọc CẢ HAI bảng trong một transaction</b> để kiểm tag có thuộc
 *       người gọi không rồi mới ghi. Tách hai bảng sang hai module sẽ chẻ đúng thao tác đó làm đôi.</li>
 *   <li><b>Chiều phụ thuộc an toàn.</b> {@code task -> tenant} đã tồn tại; chiều ngược
 *       {@code tenant -> task} sẽ ĐÓNG VÒNG và {@code ModulithTest} từ chối thẳng — nên
 *       {@code tenant} không thể đọc {@code TaskTag} về sau nếu cần, còn {@code task} đọc
 *       {@code tenant} thì được. Đặt ở {@code task} giữ hướng mở đúng chiều.</li>
 * </ul>
 *
 * <h2>E1 ⚠️ — mọi cột camelCase phải bọc nháy kép</h2>
 * {@code "profileId"}, {@code "userId"}, {@code "workspaceId"} (và {@code createdAt}/{@code updatedAt}
 * do {@code BaseEntity} lo). Quên nháy kép thì Postgres hạ chữ thường thành {@code profileid} và cột
 * không khớp — lỗi chỉ nổ lúc chạy query thật, không lúc biên dịch.
 *
 * <h2>Ba cột NOT NULL, và {@code profileId} đến từ đâu</h2>
 * ⚠️ Hệ cũ lấy {@code profileId} từ {@code User.profileId} ({@code tag-actions.ts:57-65}). <b>Trong
 * repo Java, cột đó KHÔNG BAO GIỜ được ghi</b> — {@code grep setProfileId src/main/java} cho 0 kết
 * quả. Port y nguyên sẽ làm {@code createTag} hỏng vĩnh viễn cho mọi user do hệ Java tạo ra (luôn rơi
 * vào nhánh <i>"No profile found"</i>), đúng hình dạng {@code P6-3}. Nên {@code profileId} lấy từ
 * {@code Workspace.profileId} của chính workspace đang tạo tag — thứ {@code ProfileServiceImpl
 * .createWorkspace} có ghi thật. Xem finding {@code P8-15}.
 */
@Entity
@Table(name = "\"TagCategory\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TagCategory extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "\"profileId\"", nullable = false, columnDefinition = "text")
    private String profileId;

    /** Chủ sở hữu thư viện tag. Trần 15 tag và guard trùng tên đều đếm theo cột NÀY (D5). */
    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    /**
     * E2 — trục tenant. NOT NULL trong schema, nên {@code TagCategory} implement
     * {@link WorkspaceScopedEntity} và {@code WorkspaceScopedRepositoryTest} sẽ soi mọi query trả về
     * nhiều dòng của nó.
     */
    @Override
    public String getWorkspaceId() {
        return workspaceId;
    }

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;
}
