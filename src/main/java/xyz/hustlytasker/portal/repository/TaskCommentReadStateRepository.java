package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.TaskCommentReadState;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaskCommentReadStateRepository extends JpaRepository<TaskCommentReadState, String> {

    Optional<TaskCommentReadState> findByUserIdAndTaskId(String userId, String taskId);

    /** {@code getTaskUnreadCounts} — một truy vấn cho N task thay vì N truy vấn đơn lẻ. */
    List<TaskCommentReadState> findByUserIdAndTaskIdIn(String userId, Collection<String> taskIds);
}
