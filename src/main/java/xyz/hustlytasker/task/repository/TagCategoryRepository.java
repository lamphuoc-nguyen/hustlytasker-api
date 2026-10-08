package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.task.entity.TagCategory;

import java.util.List;
import java.util.Optional;

/** P8 Giai đoạn E — thư viện tag. Xem javadoc {@link TagCategory} cho lý do bảng này thuộc `task`. */
@Repository
public interface TagCategoryRepository extends JpaRepository<TagCategory, String> {

    /**
     * E6 — danh sách tag của CHÍNH người gọi trong MỘT workspace, cũ nhất trước
     * ({@code tag-actions.ts:34-40} sắp xếp {@code createdAt asc}).
     *
     * <p>Lọc đủ cả ba trục hệ cũ lọc: {@code userId} + {@code profileId} + {@code workspaceId}.
     */
    List<TagCategory> findByUserIdAndProfileIdAndWorkspaceIdOrderByCreatedAtAsc(
            String userId, String profileId, String workspaceId);

    /**
     * E7 — trần 15 tag. ⚠️ Đếm theo <b>{@code userId} MỘT MÌNH</b>, không theo workspace.
     *
     * <p>Đây là D5, và nó là chỗ dễ "sửa cho hợp lý" nhất trong cả Giai đoạn E: {@code createTag}
     * có ghi {@code workspaceId} vào hàng mới, nên đếm theo {@code (userId, workspaceId)} nghe tự
     * nhiên hơn nhiều — trần 15 tag mỗi workspace thay vì 15 tag cho cả tài khoản. Nhưng hệ cũ đếm
     * {@code prisma.tagCategory.count({ where: { userId } })} ({@code tag-actions.ts:73}), tức
     * <b>15 tag cho toàn bộ tài khoản, cộng dồn qua mọi workspace</b>. Nới thành 15/workspace là
     * NỚI hành vi (§1.1) và không thể lặng lẽ quyết ở tầng repository.
     */
    @CrossWorkspaceQuery("D5 — trần 15 tag của hệ cũ đếm theo userId trên TOÀN tài khoản, cộng dồn "
            + "qua mọi workspace (tag-actions.ts:73). Lọc thêm workspaceId sẽ NỚI trần thành "
            + "15/workspace, tức đổi hành vi người dùng.")
    long countByUserId(String userId);

    /**
     * E7 — guard trùng tên, <b>không phân biệt hoa thường</b> ({@code mode: 'insensitive'} của hệ cũ,
     * {@code tag-actions.ts:80-82}) và cũng đếm theo {@code userId} một mình, cùng lý lẽ như trên.
     */
    @CrossWorkspaceQuery("D5 — guard trùng tên của hệ cũ soi theo userId trên toàn tài khoản "
            + "(tag-actions.ts:80-82), cùng trục với trần 15 tag ngay trên.")
    @Query("SELECT t FROM TagCategory t WHERE t.userId = :userId AND LOWER(t.name) = LOWER(:name)")
    Optional<TagCategory> findByUserIdAndNameIgnoreCase(@Param("userId") String userId,
                                                        @Param("name") String name);

    /**
     * E8 — dùng trong {@code setTaskTags} để chứng minh MỌI id client gửi lên đều là tag của chính
     * người gọi ({@code tag-actions.ts:159-164}). Trả về danh sách để so ĐỘ DÀI với đầu vào; đếm
     * không đủ vì client có thể gửi id trùng nhau.
     */
    /**
     * Quyền sở hữu tag theo người (tag-actions.ts:161) CỘNG workspace của task — OC A5 (OPEN_ITEMS N47-8): {@code userId}
     * một mình để lọt tag của chính người gọi ở workspace khác.
     */
    List<TagCategory> findByIdInAndUserIdAndWorkspaceId(List<String> ids, String userId, String workspaceId);

    /** E8 — nạp tên tag cho {@code getTaskTags}. Id đến từ {@code TaskTag} của một task đã verify. */
    @CrossWorkspaceQuery("Đầu vào là tagCategoryId đọc ra TỪ TaskTag của một task mà người gọi đã "
            + "được verifyWorkspaceAccess — trục tenant đã kẹp ở bước trước, xem TaskTagRepository.")
    List<TagCategory> findByIdIn(List<String> ids);
}
