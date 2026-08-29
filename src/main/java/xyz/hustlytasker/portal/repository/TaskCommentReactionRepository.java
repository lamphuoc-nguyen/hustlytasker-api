package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.TaskCommentReaction;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaskCommentReactionRepository extends JpaRepository<TaskCommentReaction, String> {

    /** Aggregation cho feed — một truy vấn cho toàn bộ comment của task, gom theo commentId ở tầng service. */
    List<TaskCommentReaction> findByCommentIdIn(Collection<String> commentIds);

    /** Toggle (msg không vẽ, class diagram {@code toggleReactionViaToken}): khách qua link luôn có
     * {@code viaShareLinkId} khác null, {@code userId} null — xem javadoc {@code TaskCommentReaction}. */
    Optional<TaskCommentReaction> findByCommentIdAndViaShareLinkIdAndEmoji(
            String commentId, String viaShareLinkId, String emoji);

    /**
     * F11 {@code toggleTaskCommentReaction} — bản dành cho NHÂN VIÊN. Không thể tái dùng finder ở
     * trên với {@code viaShareLinkId=null}: tham số {@code null} trong derived query dịch thành
     * {@code IS NULL}, tức khớp MỌI reaction của MỌI nhân viên có cùng emoji trên comment đó (mọi
     * hàng nhân viên đều có {@code viaShareLinkId=null}) — {@code Optional} trả về nhiều hơn 1 dòng sẽ
     * ném {@code IncorrectResultSizeDataAccessException} ngay khi có 2 người khác nhau cùng thả 1 emoji.
     * Lọc đúng theo {@code userId} thay vì {@code viaShareLinkId} mới xác định đúng 1 dòng.
     */
    Optional<TaskCommentReaction> findByCommentIdAndUserIdAndEmoji(String commentId, String userId, String emoji);
}
