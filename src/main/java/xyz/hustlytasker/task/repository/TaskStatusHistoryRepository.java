package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.task.entity.TaskStatusHistory;

import java.util.List;

public interface TaskStatusHistoryRepository extends JpaRepository<TaskStatusHistory, String> {

    /** Dòng thời gian của một task, cũ nhất trước — đúng thứ tự đọc một audit trail. */
    List<TaskStatusHistory> findByTaskIdOrderByCreatedAtAsc(String taskId);

    /** Velox review policy — has this task ever been moved to {@code toStatus} (e.g. sent to the client)? */
    boolean existsByTaskIdAndToStatus(String taskId, String toStatus);
}
