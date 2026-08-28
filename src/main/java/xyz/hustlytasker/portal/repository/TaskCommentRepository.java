package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;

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
}
