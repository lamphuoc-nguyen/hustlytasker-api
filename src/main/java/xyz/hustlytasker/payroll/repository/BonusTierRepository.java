package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.entity.BonusTier;

import java.util.List;

/**
 * Payroll period round A (V83) — bonus tiers of an agency profile (profile-scoped: every multi-row query filters
 * {@code profileId}, WorkspaceScopedRepositoryTest's second axis). No row = no bonus, Lock still succeeds (as a missing
 * {@code BonusConfig} did, D9).
 */
@Repository
public interface BonusTierRepository extends JpaRepository<BonusTier, String> {

    /** The profile's tiers, rank 1 first. */
    List<BonusTier> findByProfileIdOrderByRankAsc(String profileId);

    /**
     * PATCH bonus-config replaces the whole list: this bulk DELETE runs at once (a derived delete would be flushed AFTER the
     * new tiers' inserts and trip the (profileId, rank) unique), then the new tiers are saved in the same transaction.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM BonusTier b WHERE b.profileId = :profileId")
    int deleteByProfileId(@Param("profileId") String profileId);
}
