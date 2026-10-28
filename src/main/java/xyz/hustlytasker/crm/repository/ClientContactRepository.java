package xyz.hustlytasker.crm.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.crm.entity.ClientContact;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ClientContactRepository extends JpaRepository<ClientContact, String> {

    /** A brand's contacts (brand-wide and every project's), A to Z. The service filters archived / project. */
    List<ClientContact> findByProfileIdAndClientIdOrderByNameAscIdAsc(String profileId, Integer clientId);

    /**
     * Video review R3 (Q1 = C) — ONE workspace's contacts of a brand (brand-wide and every project's), A to Z. The original
     * shared rows ({@code workspaceId} null) are never in it.
     */
    List<ClientContact> findByProfileIdAndClientIdAndWorkspaceIdOrderByNameAscIdAsc(String profileId, Integer clientId,
                                                                                  String workspaceId);

    /** Probe-safe lookup inside one workspace's list: another workspace's copy reads exactly like a missing one. */
    Optional<ClientContact> findByIdAndProfileIdAndClientIdAndWorkspaceId(String id, String profileId, Integer clientId,
                                                                          String workspaceId);

    /** Probe-safe lookup: another profile's contact id reads exactly like a missing one. */
    Optional<ClientContact> findByIdAndProfileIdAndClientId(String id, String profileId, Integer clientId);

    /** The contacts of one invite request, all within the caller's profile. */
    List<ClientContact> findByProfileIdAndIdIn(String profileId, Collection<String> ids);

    /**
     * W5 review fix — the contact, row-locked FOR UPDATE: archiving takes it so a concurrent personal-link open (which
     * reads it FOR SHARE) either finishes first — its session is then seen and ended — or sees the contact archived.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ClientContact c WHERE c.id = :id AND c.profileId = :profileId AND c.clientId = :clientId")
    Optional<ClientContact> findForUpdate(@Param("id") String id, @Param("profileId") String profileId,
                                          @Param("clientId") Integer clientId);

    /** {@link #findForUpdate} inside one workspace's list (video review R3). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ClientContact c WHERE c.id = :id AND c.profileId = :profileId AND c.clientId = :clientId "
            + "AND c.workspaceId = :workspaceId")
    Optional<ClientContact> findForUpdateInWorkspace(@Param("id") String id, @Param("profileId") String profileId,
                                                     @Param("clientId") Integer clientId,
                                                     @Param("workspaceId") String workspaceId);

    /** W5 review fix — the contact FOR SHARE, for opening a personal link (see {@link #findForUpdate}). */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT c FROM ClientContact c WHERE c.id = :id")
    Optional<ClientContact> findByIdForShare(@Param("id") String id);

    /** Public unsubscribe link: the 256-bit token names exactly one row. */
    Optional<ClientContact> findByEmailUnsubscribeToken(String emailUnsubscribeToken);
}
