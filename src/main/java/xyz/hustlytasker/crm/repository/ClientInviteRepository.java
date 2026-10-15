package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.crm.entity.ClientInvite;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface ClientInviteRepository extends JpaRepository<ClientInvite, String> {

    /** A task's invites, oldest first (live and revoked) — the Share dialog's list. */
    List<ClientInvite> findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(String workspaceId, String taskId);

    /** A task's live invites — the recipients of its client messages. */
    List<ClientInvite> findByWorkspaceIdAndTaskIdAndRevokedAtIsNullOrderByCreatedAtAscIdAsc(String workspaceId,
                                                                                             String taskId);

    Optional<ClientInvite> findByWorkspaceIdAndTaskIdAndContactIdAndRevokedAtIsNull(String workspaceId, String taskId,
                                                                                    String contactId);

    Optional<ClientInvite> findByIdAndWorkspaceIdAndTaskId(String id, String workspaceId, String taskId);

    /** The personal link: sha256 of the token is the only way in. */
    Optional<ClientInvite> findByTokenHash(String tokenHash);

    /**
     * W5 review fix — opening a personal link, as ONE conditional UPDATE before any session is created: 0 rows = revoked
     * meanwhile. Its row lock orders open and revoke: a revoke that commits first makes this 0; one that comes second
     * waits for this open to commit and then sees (and ends) the session it created.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ClientInvite i SET i.lastOpenedAt = :now WHERE i.id = :id AND i.revokedAt IS NULL")
    int markOpenedIfLive(@Param("id") String id, @Param("now") LocalDateTime now);

    /** W5 review fix — revoking, conditionally: never un-revokes, never writes a stale row back; 0 = already revoked. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ClientInvite i SET i.revokedAt = :now, i.revokedById = :by WHERE i.id = :id AND i.revokedAt IS NULL")
    int revokeIfLive(@Param("id") String id, @Param("by") String revokedById, @Param("now") LocalDateTime now);

    /**
     * W5 review fix — the live invites on the tasks of one client (brand or project) across the profile's workspaces:
     * after the client moved to another brand, their contacts may no longer fit those tasks.
     */
    @CrossWorkspaceQuery("by a client of the caller's profile: its tasks span the profile's (monthly) workspaces")
    @Query("SELECT i FROM ClientInvite i WHERE i.revokedAt IS NULL AND i.taskId IN "
            + "(SELECT t.id FROM Task t WHERE t.clientId = :clientId AND t.workspaceId IN "
            + "(SELECT w.id FROM Workspace w WHERE w.profileId = :profileId))")
    List<ClientInvite> findLiveOnTasksOfClient(@Param("clientId") Integer clientId, @Param("profileId") String profileId);

    /**
     * A contact's live invites, every workspace — a contact belongs to the profile's brand, and its invites follow the
     * brand's tasks across the profile's (monthly) workspaces. Called with a contact the caller loaded by profileId.
     */
    @CrossWorkspaceQuery("by contact: the contact was loaded within the caller's profile; its invites span that profile's workspaces")
    List<ClientInvite> findByContactIdAndRevokedAtIsNull(String contactId);

    /**
     * Video review R3 — one workspace's live invites of a contact. Archiving a workspace's contact copy ends the invites its
     * shared original carried in that workspace (made before the conversion), and only there.
     */
    List<ClientInvite> findByWorkspaceIdAndContactIdAndRevokedAtIsNull(String workspaceId, String contactId);

    /**
     * Inviting the same contact twice reuses the live invite: the partial unique index
     * ("contactId","taskId") WHERE "revokedAt" IS NULL decides under concurrent clicks — 0 = one already exists, re-read it.
     */
    @Modifying
    @Query(value = """
            INSERT INTO "ClientInvite" (id, "workspaceId", "contactId", "taskId", "tokenHash", "tokenEncrypted",
                                        "createdById", "createdAt")
            VALUES (:id, :workspaceId, :contactId, :taskId, :tokenHash, :tokenEncrypted, :createdById, :now)
            ON CONFLICT ("contactId", "taskId") WHERE "revokedAt" IS NULL DO NOTHING
            """, nativeQuery = true)
    int insertIfNoLiveInvite(@Param("id") String id,
                             @Param("workspaceId") String workspaceId,
                             @Param("contactId") String contactId,
                             @Param("taskId") String taskId,
                             @Param("tokenHash") String tokenHash,
                             @Param("tokenEncrypted") String tokenEncrypted,
                             @Param("createdById") String createdById,
                             @Param("now") LocalDateTime now);
}
