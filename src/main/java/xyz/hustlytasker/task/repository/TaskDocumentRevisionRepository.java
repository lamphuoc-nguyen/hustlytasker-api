package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import xyz.hustlytasker.task.entity.TaskDocumentRevision;

import java.util.List;
import java.util.Optional;

/** VX-E04. Every query carries {@code workspaceId} as well as the task — the caller resolved both. */
public interface TaskDocumentRevisionRepository extends JpaRepository<TaskDocumentRevision, String> {

    List<TaskDocumentRevision> findByWorkspaceIdAndTaskIdOrderByNumberDesc(String workspaceId, String taskId);

    /** QA S3B-003: a frozen revision is what a document's writer hands in. */
    boolean existsByWorkspaceIdAndTaskId(String workspaceId, String taskId);

    Optional<TaskDocumentRevision> findFirstByWorkspaceIdAndTaskIdOrderByNumberDesc(String workspaceId, String taskId);

    Optional<TaskDocumentRevision> findByWorkspaceIdAndTaskIdAndNumber(String workspaceId, String taskId, Integer number);

    /** Held until the transaction ends — two "New version" clicks on one task number their versions one after the other. */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext('task-document-revision:' || :taskId))", nativeQuery = true)
    void lockForTask(@Param("taskId") String taskId);
}
