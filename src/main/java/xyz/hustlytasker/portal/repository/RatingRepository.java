package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.Rating;

@Repository
public interface RatingRepository extends JpaRepository<Rating, String> {

    /** §4 rule 5 / D2 — {@code Rating_taskId_key} UNIQUE. Pre-check trước khi insert, xem javadoc service. */
    boolean existsByTaskId(String taskId);
}
