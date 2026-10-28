package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.entity.TaskColumnValue;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaskColumnValueRepository extends JpaRepository<TaskColumnValue, String> {

    /** A column definition is profile-wide; its cell values always retain the task's folder and assignee scope. */
    @Query("SELECT v FROM TaskColumnValue v JOIN Task t ON t.id = v.taskId "
            + "WHERE v.columnId IN :columnIds AND v.profileId = :profileId "
            + "AND t.workspaceId = :workspaceId AND (:assigneeId IS NULL OR t.assigneeId = :assigneeId)")
    List<TaskColumnValue> findVisibleValues(@Param("columnIds") Collection<String> columnIds,
                                          @Param("profileId") String profileId,
                                          @Param("workspaceId") String workspaceId,
                                          @Param("assigneeId") String assigneeId);

    Optional<TaskColumnValue> findByColumnIdAndTaskId(String columnId, String taskId);
}
