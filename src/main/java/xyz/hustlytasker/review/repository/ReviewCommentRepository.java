package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import xyz.hustlytasker.review.entity.ReviewComment;

import java.time.LocalDateTime;
import java.util.List;

public interface ReviewCommentRepository extends JpaRepository<ReviewComment, String> {

    /**
     * Danh sách comment nội bộ của một version, mới nhất trước. Khớp thẳng index
     * {@code ReviewComment_versionId_isInternal_deletedAt_createdAt_idx} — đổi thứ tự tham số ở đây
     * là đi lệch khỏi index đó.
     *
     * <p>Chỉ trả comment {@code internal=true}: F07 là phía nhân viên. Comment của khách
     * ({@code internal=false}, tạo qua F08) không hiện ở đây — đúng ranh giới {@code isInternal} mà
     * schema đã vẽ sẵn.
     */
    List<ReviewComment> findByVersionIdAndInternalTrueAndDeletedAtIsNullOrderByCreatedAtDesc(String versionId);

    /**
     * F08 — mặt kia của cùng ranh giới {@code isInternal}: những gì KHÁCH được thấy trên {@code /r/}.
     * Cũ nhất trước, ngược chiều câu trên, vì đây là một cuộc trao đổi đọc xuôi theo thời gian chứ
     * không phải một hộp thư đọc từ mới nhất.
     */
    List<ReviewComment> findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(String versionId);

    /**
     * #12: {@code $transaction} của bản Next.js cũ — tạo comment và tăng {@code commentCount} phải
     * cùng thắng hoặc cùng thua. Ở Spring, cả insert (qua {@code save}) và câu UPDATE này chạy trong
     * MỘT {@code @Transactional} ở tầng service; không cần {@code @Modifying(clearAutomatically)} vì
     * không có CAS nào ở đây — {@code commentCount} không quyết định quyền ghi của ai cả, chỉ là số
     * hiển thị, nên tăng vô điều kiện là đủ.
     */
    @Modifying
    @Query("UPDATE ReviewVersion v SET v.commentCount = v.commentCount + 1 WHERE v.id = :versionId")
    void incrementCommentCount(@Param("versionId") String versionId);

    @Modifying
    @Query("""
            UPDATE ReviewComment c SET c.resolvedAt = :resolvedAt, c.resolvedById = :resolvedById
            WHERE c.id = :id AND c.resolvedAt IS NULL
            """)
    int resolveIfOpen(@Param("id") String id,
                       @Param("resolvedAt") LocalDateTime resolvedAt,
                       @Param("resolvedById") String resolvedById);

    /** #41: đóng mọi comment gốc còn mở của một version khi editor báo đã sửa xong (best-effort). */
    @Modifying
    @Query("""
            UPDATE ReviewComment c SET c.resolvedAt = :resolvedAt, c.resolvedById = :resolvedById
            WHERE c.versionId = :versionId AND c.parentId IS NULL
                  AND c.resolvedAt IS NULL AND c.deletedAt IS NULL
            """)
    int resolveAllOpenRootComments(@Param("versionId") String versionId,
                                    @Param("resolvedAt") LocalDateTime resolvedAt,
                                    @Param("resolvedById") String resolvedById);
}
