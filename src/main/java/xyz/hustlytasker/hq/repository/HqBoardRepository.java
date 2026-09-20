package xyz.hustlytasker.hq.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqBoard;

import java.util.List;
import java.util.Optional;

@Repository
public interface HqBoardRepository extends JpaRepository<HqBoard, String> {

    List<HqBoard> findByProfileIdOrderByUpdatedAtDesc(String profileId);

    Optional<HqBoard> findByIdAndProfileId(String id, String profileId);

    long countByProfileId(String profileId);

    long countByProfileIdAndFolderId(String profileId, String folderId);
}
