package xyz.hustlytasker.client.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.client.entity.BrandFolder;

import java.util.List;
import java.util.Optional;

@Repository
public interface BrandFolderRepository extends JpaRepository<BrandFolder, String> {

    /** The agency's folders in tree order. */
    List<BrandFolder> findByProfileIdOrderByPositionAscCreatedAtAsc(String profileId);

    /** Scoped by profile on purpose: an id from another agency reads as "not found", never as someone else's row. */
    Optional<BrandFolder> findByIdAndProfileId(String id, String profileId);

    /** Case-insensitive, because two headings differing only in case are two ways to lose a brand. */
    boolean existsByProfileIdAndNameIgnoreCase(String profileId, String name);

    long countByProfileId(String profileId);
}
