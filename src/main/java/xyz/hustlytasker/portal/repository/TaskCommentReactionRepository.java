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
}
