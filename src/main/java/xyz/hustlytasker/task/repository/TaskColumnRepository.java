package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.entity.TaskColumn;

import java.util.List;
import java.util.Optional;

@Repository
public interface TaskColumnRepository extends JpaRepository<TaskColumn, String> {

    List<TaskColumn> findByProfileIdAndClientIdInOrderBySortOrderAscCreatedAtAsc(String profileId,
                                                                                 List<Integer> clientIds);

    Optional<TaskColumn> findByIdAndProfileId(String id, String profileId);

    long countByProfileIdAndClientId(String profileId, Integer clientId);

    boolean existsByClientIdAndNameIgnoreCase(Integer clientId, String name);
}
