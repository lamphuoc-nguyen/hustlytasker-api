package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.entity.TaskColumnValue;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaskColumnValueRepository extends JpaRepository<TaskColumnValue, String> {

    List<TaskColumnValue> findByColumnIdIn(Collection<String> columnIds);

    Optional<TaskColumnValue> findByColumnIdAndTaskId(String columnId, String taskId);
}
