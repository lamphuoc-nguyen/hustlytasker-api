package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.TaskProjectFile;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaskProjectFileRepository extends JpaRepository<TaskProjectFile, String> {

    /** The task's backups, newest (the current file) first. */
    List<TaskProjectFile> findByProfileIdAndTaskIdAndStatusOrderByCreatedAtDesc(String profileId, String taskId,
                                                                               String status);

    Optional<TaskProjectFile> findByIdAndProfileIdAndTaskId(String id, String profileId, String taskId);

    long countByProfileIdAndTaskIdAndStatus(String profileId, String taskId, String status);

    /** Bytes of READY project files across an agency pool — counted into the plan's storage, like review media. */
    @Query("SELECT COALESCE(SUM(f.sizeBytes), 0) FROM TaskProjectFile f WHERE f.profileId IN :profileIds AND f.status = 'READY'")
    long sumReadyBytesByProfileIdIn(@Param("profileIds") Collection<String> profileIds);
}
