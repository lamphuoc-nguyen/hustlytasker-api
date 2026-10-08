package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.crm.entity.ClientLink;

import java.util.List;
import java.util.Optional;

@Repository
public interface ClientLinkRepository extends JpaRepository<ClientLink, String> {

    /** Oldest first — the card lists links in the order they were added. */
    List<ClientLink> findByProfileIdAndClientIdOrderByCreatedAtAsc(String profileId, Integer clientId);

    long countByProfileIdAndClientId(String profileId, Integer clientId);

    /** Probe-safe lookup: another profile's link id reads exactly like a missing one. */
    Optional<ClientLink> findByIdAndProfileIdAndClientId(String id, String profileId, Integer clientId);
}
