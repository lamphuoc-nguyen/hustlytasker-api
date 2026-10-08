package xyz.hustlytasker.hq.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqStage;

import java.util.List;
import java.util.Optional;

@Repository
public interface HqStageRepository extends JpaRepository<HqStage, String> {

    List<HqStage> findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(String profileId, String boardId);

    Optional<HqStage> findByIdAndProfileId(String id, String profileId);

    long countByProfileIdAndBoardId(String profileId, String boardId);
}
