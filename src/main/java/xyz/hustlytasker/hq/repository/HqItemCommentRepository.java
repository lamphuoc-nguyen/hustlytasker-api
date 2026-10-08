package xyz.hustlytasker.hq.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqItemComment;

import java.util.List;
import java.util.Optional;

@Repository
public interface HqItemCommentRepository extends JpaRepository<HqItemComment, String> {

    List<HqItemComment> findByProfileIdAndItemIdOrderByCreatedAtAsc(String profileId, String itemId);

    Optional<HqItemComment> findByIdAndProfileId(String id, String profileId);

    long countByProfileIdAndItemId(String profileId, String itemId);
}
