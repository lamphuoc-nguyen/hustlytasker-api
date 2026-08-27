package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.GuestSession;

import java.util.Optional;

@Repository
public interface GuestSessionRepository extends JpaRepository<GuestSession, String> {

    /**
     * F08 A7 — namespaced lookup, deliberately. {@code tokenHash} is UNIQUE globally in the DB, but a
     * token minted for one share link must never authenticate on another; the query enforces that
     * itself instead of relying on a follow-up check some future call site could omit.
     */
    Optional<GuestSession> findByShareLinkIdAndTokenHash(String shareLinkId, String tokenHash);
}
