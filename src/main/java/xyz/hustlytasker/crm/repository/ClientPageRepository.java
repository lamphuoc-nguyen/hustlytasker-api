package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.crm.entity.ClientPage;

import java.util.List;
import java.util.Optional;

@Repository
public interface ClientPageRepository extends JpaRepository<ClientPage, String> {

    /** Oldest first — the cards sit in the order they were added. */
    List<ClientPage> findByProfileIdAndClientIdOrderByCreatedAtAsc(String profileId, Integer clientId);

    long countByProfileIdAndClientId(String profileId, Integer clientId);

    /** Probe-safe lookup: another profile's page id reads exactly like a missing one. */
    Optional<ClientPage> findByIdAndProfileIdAndClientId(String id, String profileId, Integer clientId);
}
