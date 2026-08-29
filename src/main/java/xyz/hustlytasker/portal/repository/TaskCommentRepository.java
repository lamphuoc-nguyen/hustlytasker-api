package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;

import java.util.Collection;
import java.util.List;

@Repository
public interface TaskCommentRepository extends JpaRepository<TaskComment, String> {

    /**
     * F09 C5 {@code getCommentFeedViaToken} — lọc theo {@code visibility}, KHÔNG theo {@code authorType}.
     * A-open-6 hỏi "chỉ bình luận của khách, hay cả bình luận nhân viên đánh dấu hiện cho khách?" — câu trả
     * lời không phụ thuộc vào việc đó: cột {@code visibility} TỰ THÂN đã là "ai được thấy", bất kể ai viết.
     * Lọc theo đúng cột mang tên đúng ý nghĩa, thay vì lọc theo {@code authorType} rồi đoán.
     */
    List<TaskComment> findByTaskIdAndVisibilityAndDeletedFalseOrderByCreatedAtAsc(
            String taskId, CommentVisibility visibility);

    /**
     * F11 msg#9 — feed NHÂN VIÊN thấy cả {@code INTERNAL} lẫn {@code CLIENT}, khác finder ở trên (chỉ
     * {@code CLIENT}) mà không thể tái dùng bằng cách gọi 2 lần: mỗi lần gọi mất 1 round-trip DB và đòi
     * merge-sort lại bằng tay ở tầng Java cho một việc mà một câu query không lọc {@code visibility} đã
     * làm xong.
     */
    List<TaskComment> findByTaskIdAndDeletedFalseOrderByCreatedAtAsc(String taskId);

    /**
     * F11 {@code getTaskUnreadCounts(workspaceId, taskIds)} — một câu query cho N task. "Chưa đọc" = số
     * bình luận còn sống được tạo SAU {@code TaskCommentReadState.lastReadAt} của chính user đó cho task đó;
     * không có dòng {@code TaskCommentReadState} nghĩa là chưa từng đọc, nên toàn bộ bình luận còn sống đều
     * tính là chưa đọc (vế {@code r.lastReadAt is null}). Không loại bình luận của chính user đó — không có
     * diagram nào vẽ ngoại lệ "bình luận của chính mình không tính là chưa đọc", nên không tự thêm luật đó.
     */
    @Query("""
            select c.taskId as taskId, count(c) as unreadCount
            from TaskComment c
            left join TaskCommentReadState r on r.taskId = c.taskId and r.userId = :userId
            where c.taskId in :taskIds and c.deleted = false
              and (r.lastReadAt is null or c.createdAt > r.lastReadAt)
            group by c.taskId
            """)
    List<TaskUnreadCount> countUnreadByTaskIds(@Param("userId") String userId,
                                                @Param("taskIds") Collection<String> taskIds);

    interface TaskUnreadCount {
        String getTaskId();

        Long getUnreadCount();
    }
}
