package xyz.hustlytasker.hq.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.hq.entity.HqItem;

import java.time.LocalDateTime;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface HqItemRepository extends JpaRepository<HqItem, String> {

    List<HqItem> findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(String profileId, String boardId);

    List<HqItem> findByProfileIdAndBoardIdIn(String profileId, Collection<String> boardIds);

    List<HqItem> findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(String profileId, String stageId);

    Optional<HqItem> findByIdAndProfileId(String id, String profileId);

    /**
     * Saves the document only if nobody saved since {@code baseVersion} was read — 0 rows means a conflict. The caller
     * then refetches and decides; nothing is overwritten silently.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE HqItem i SET i.document = :document, i.documentVersion = i.documentVersion + 1,
                i.documentUpdatedAt = :now, i.documentUpdatedById = :userId, i.updatedAt = :now
            WHERE i.id = :id AND i.profileId = :profileId AND i.documentVersion = :baseVersion
            """)
    int casSaveDocument(@Param("id") String id,
                        @Param("profileId") String profileId,
                        @Param("baseVersion") int baseVersion,
                        @Param("document") String document,
                        @Param("userId") String userId,
                        @Param("now") LocalDateTime now);
}
