package xyz.hustlytasker.hq.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqItemFile;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface HqItemFileRepository extends JpaRepository<HqItemFile, String> {

    List<HqItemFile> findByProfileIdAndItemIdAndStatusOrderByCreatedAtDesc(String profileId, String itemId, String status);

    /** VX-E20 — the board's Files tab: every READY file on the given items, newest first. */
    List<HqItemFile> findByProfileIdAndItemIdInAndStatusOrderByCreatedAtDesc(String profileId, Collection<String> itemIds,
                                                                         String status);

    Optional<HqItemFile> findByIdAndProfileId(String id, String profileId);

    /** N83 — cùng lý do với {@code TaskProjectFileRepository#findByIdAndProfileIdAndTaskIdForUpdate}. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM HqItemFile f WHERE f.id = :id AND f.profileId = :profileId")
    Optional<HqItemFile> findByIdAndProfileIdForUpdate(@Param("id") String id, @Param("profileId") String profileId);

    long countByProfileIdAndItemIdAndStatus(String profileId, String itemId, String status);

    /** Bytes of READY files across an agency pool — counted into the plan's storage, like review media. */
    @Query("SELECT COALESCE(SUM(f.sizeBytes), 0) FROM HqItemFile f WHERE f.profileId IN :profileIds AND f.status = 'READY'")
    long sumReadyBytesByProfileIdIn(@Param("profileIds") Collection<String> profileIds);
}
