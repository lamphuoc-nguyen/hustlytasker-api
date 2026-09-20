package xyz.hustlytasker.hq.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqFolder;

import java.util.List;
import java.util.Optional;

@Repository
public interface HqFolderRepository extends JpaRepository<HqFolder, String> {

    List<HqFolder> findByProfileIdOrderByNameAsc(String profileId);

    Optional<HqFolder> findByIdAndProfileId(String id, String profileId);

    long countByProfileId(String profileId);
}
