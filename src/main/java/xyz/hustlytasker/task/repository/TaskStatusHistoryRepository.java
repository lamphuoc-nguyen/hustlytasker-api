package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.task.entity.TaskStatusHistory;

import java.util.List;

public interface TaskStatusHistoryRepository extends JpaRepository<TaskStatusHistory, String> {

    /** Dòng thời gian của một task, cũ nhất trước — đúng thứ tự đọc một audit trail. */
    List<TaskStatusHistory> findByTaskIdOrderByCreatedAtAsc(String taskId);

    /** Velox review policy — has this task ever been moved to {@code toStatus} (e.g. sent to the client)? */
    boolean existsByTaskIdAndToStatus(String taskId, String toStatus);

    /**
     * Velox production analytics: when each task last entered {@code toStatus} — {@code [taskId, max(createdAt)]}.
     * The caller passes ids it already loaded for ONE workspace (history rows carry no workspace column of their own).
     */
    @org.springframework.data.jpa.repository.Query("""
            SELECT h.taskId, MAX(h.createdAt) FROM TaskStatusHistory h
             WHERE h.taskId IN :taskIds AND h.toStatus = :toStatus
             GROUP BY h.taskId
            """)
    List<Object[]> lastEnteredAt(@org.springframework.data.repository.query.Param("taskIds") java.util.Collection<String> taskIds,
                                 @org.springframework.data.repository.query.Param("toStatus") String toStatus);
}
