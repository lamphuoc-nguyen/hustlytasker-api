package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.task.entity.TaskDocumentComment;

import java.util.List;
import java.util.Optional;

/** VX-E04. Every query carries {@code workspaceId} as well as the task — the caller resolved both. */
public interface TaskDocumentCommentRepository extends JpaRepository<TaskDocumentComment, String> {

    List<TaskDocumentComment> findByWorkspaceIdAndTaskIdOrderByCreatedAtAsc(String workspaceId, String taskId);

    Optional<TaskDocumentComment> findByIdAndWorkspaceIdAndTaskId(String id, String workspaceId, String taskId);

    long countByWorkspaceIdAndTaskId(String workspaceId, String taskId);
}
