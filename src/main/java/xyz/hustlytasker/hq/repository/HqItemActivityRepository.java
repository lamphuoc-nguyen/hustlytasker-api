package xyz.hustlytasker.hq.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqItemActivity;

import java.util.List;
import java.util.Optional;

@Repository
public interface HqItemActivityRepository extends JpaRepository<HqItemActivity, String> {

    List<HqItemActivity> findByProfileIdAndItemIdOrderByCreatedAtDesc(String profileId, String itemId, Pageable page);

    Optional<HqItemActivity> findFirstByProfileIdAndItemIdOrderByCreatedAtDesc(String profileId, String itemId);
}
