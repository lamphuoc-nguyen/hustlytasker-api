package xyz.hustlytasker.hq.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqItem;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface HqItemRepository extends JpaRepository<HqItem, String> {

    List<HqItem> findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(String profileId, String boardId);

    List<HqItem> findByProfileIdAndBoardIdIn(String profileId, Collection<String> boardIds);

    List<HqItem> findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(String profileId, String stageId);

    Optional<HqItem> findByIdAndProfileId(String id, String profileId);
}
