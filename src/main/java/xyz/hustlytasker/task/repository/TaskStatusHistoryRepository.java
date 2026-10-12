package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Outcome;

import java.util.Collection;
import java.util.List;

/**
 * Ghi: chỉ qua {@code task.util.TaskStatusRecorder}. Đọc: từ V67 bảng có cả dòng {@link Outcome#SKIPPED} — mọi câu hỏi
 * dạng "task đã từng vào status X chưa / lần cuối lúc nào" đi qua các method lọc {@code CHANGED} bên dưới, không tự
 * viết lại {@code existsByTaskIdAndToStatus...} không lọc.
 */
public interface TaskStatusHistoryRepository extends JpaRepository<TaskStatusHistory, String> {

    /** Dòng thời gian của một task, cũ nhất trước — đúng thứ tự đọc một audit trail. Có CẢ dòng bỏ qua (§14). */
    List<TaskStatusHistory> findByTaskIdOrderByCreatedAtAsc(String taskId);

    /**
     * The review player's view of ONE cut of a task (§14 "đọc được ngay trong trình phát"): the task's rows tied to that
     * cut, plus the task-level rows tied to no cut (manual moves, deadlines, assignment). Rows of the task's OTHER outputs
     * are left out. Oldest first, skipped rows included — like {@link #findByTaskIdOrderByCreatedAtAsc}.
     */
    @Query("""
            SELECT h FROM TaskStatusHistory h
             WHERE h.taskId = :taskId AND (h.assetId = :assetId OR h.assetId IS NULL)
             ORDER BY h.createdAt ASC
            """)
    List<TaskStatusHistory> findForAsset(@Param("taskId") String taskId, @Param("assetId") String assetId);

    /**
     * Velox review policy — has this task ever REALLY been moved to {@code toStatus} (e.g. sent to the client)? A skipped
     * automation aimed at that status does not count (V67).
     */
    default boolean existsByTaskIdAndToStatus(String taskId, String toStatus) {
        return existsByTaskIdAndToStatusAndOutcome(taskId, toStatus, Outcome.CHANGED);
    }

    boolean existsByTaskIdAndToStatusAndOutcome(String taskId, String toStatus, Outcome outcome);

    /**
     * R8 for READY (review module): has this version's READY already MOVED this task? A replayed event must then change
     * and announce nothing (AC2). Only {@code CHANGED} rows count — skip rows are de-duplicated by their own event key.
     */
    boolean existsByTaskIdAndVersionIdAndTriggerAndOutcome(String taskId, String versionId,
                                                           TaskStatusHistory.Trigger trigger, Outcome outcome);

    /**
     * Velox production analytics: when each task last entered {@code toStatus} — {@code [taskId, max(createdAt)]}.
     * The caller passes ids it already loaded for ONE workspace (history rows carry no workspace column of their own).
     * Real moves only (V67): a skipped automation never "entered" anything.
     */
    default List<Object[]> lastEnteredAt(Collection<String> taskIds, String toStatus) {
        return lastEnteredAt(taskIds, toStatus, Outcome.CHANGED);
    }

    @Query("""
            SELECT h.taskId, MAX(h.createdAt) FROM TaskStatusHistory h
             WHERE h.taskId IN :taskIds AND h.toStatus = :toStatus AND h.outcome = :outcome
             GROUP BY h.taskId
            """)
    List<Object[]> lastEnteredAt(@Param("taskIds") Collection<String> taskIds,
                                 @Param("toStatus") String toStatus,
                                 @Param("outcome") Outcome outcome);
}
