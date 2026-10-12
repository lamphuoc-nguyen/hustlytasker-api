package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.TaskHandoff;

import java.util.Optional;

@Repository
public interface TaskHandoffRepository extends JpaRepository<TaskHandoff, String> {

    Optional<TaskHandoff> findByTaskIdAndProfileId(String taskId, String profileId);
}
