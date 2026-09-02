package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import xyz.hustlytasker.review.entity.ReviewComment;

import java.time.LocalDateTime;
import java.util.Collection;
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

    /**
     * F16 D9.2 — bao nhiêu {@code ReviewComment} sẽ BỊ HUỶ nếu một lô version bị purge.
     *
     * <p>{@code ReviewComment_versionId_fkey} là {@code ON DELETE CASCADE}: xoá một version cuốn theo
     * mọi comment của nó, <b>kể cả comment của KHÁCH</b> ({@code internal = false}, tạo qua F08) —
     * và class diagram của F16 KHÔNG vẽ bảng này ở đâu cả. Mất mát đó là thứ D9.2 <b>cố ý chấp nhận</b>
     * để đi đúng workflow cũ, chứ không phải thứ chưa ai biết.
     *
     * <p>Câu đếm này là một trong ba cách D9.2 giữ cho nó không thành mất mát ÂM THẦM: dry-run báo con
     * số ra log mỗi lượt, một test ghim đúng đường cascade, và H16 gác việc bật xoá thật. Không lọc
     * {@code deletedAt}: cascade không quan tâm dòng đã soft-delete hay chưa, và con số phải nói đúng
     * những gì DB sẽ làm.
     */
    @Query("SELECT count(c) FROM ReviewComment c WHERE c.versionId IN :versionIds")
    long countByVersionIdIn(@Param("versionIds") Collection<String> versionIds);
}
