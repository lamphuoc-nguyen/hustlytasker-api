package xyz.hustlytasker.discussion.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.discussion.entity.ProjectMessage;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Channel queries take the channel as {@code dm} + {@code clientId}/{@code audience} or {@code dmKey}; the unused half
 * gets a sentinel (-1 / "") rather than null, so no parameter is untyped. Feeds across channels only see what the
 * caller may: every project/client channel of the agency, and their own direct messages ({@code meFirst}/{@code meLast}
 * = "{me}:%" / "%:{me}").
 */
@Repository
public interface ProjectMessageRepository extends JpaRepository<ProjectMessage, String> {

    String IN_CHANNEL = "m.profileId = :profileId AND m.deletedAt IS NULL AND ("
            + "(:dm = false AND m.clientId = :clientId AND m.audience = :audience) OR (:dm = true AND m.dmKey = :dmKey))";

    /** Every project/client channel, the agency's Global channel (dmKey 'global'), and the caller's own DMs. */
    String VISIBLE = "m.profileId = :profileId AND m.deletedAt IS NULL AND ("
            + "m.clientId IS NOT NULL OR m.dmKey = 'global' OR m.dmKey LIKE :meFirst OR m.dmKey LIKE :meLast)";

    /**
     * Editor scope on top of {@link #VISIBLE}, for the feeds: an admin ({@code allChannels}) keeps every channel; an
     * editor keeps Global and their DMs (dmKey set) and only the team channels of {@code projectIds} — never a client
     * conversation. In the query, not after it, so a page is always a full page of what the caller may read.
     * {@code projectIds} is never empty: callers add the -1 sentinel (no project has that id).
     */
    String IN_SCOPE = "(:allChannels = true OR m.dmKey IS NOT NULL "
            + "OR (m.audience <> 'CLIENT' AND m.clientId IN :projectIds))";

    /** Newest first, older than {@code before} — a page of history (the caller reverses it for display). */
    @Query("SELECT m FROM ProjectMessage m WHERE " + IN_CHANNEL
            + " AND m.createdAt < :before ORDER BY m.createdAt DESC, m.id DESC")
    List<ProjectMessage> findPageBefore(@Param("profileId") String profileId,
                                        @Param("dm") boolean dm,
                                        @Param("clientId") Integer clientId,
                                        @Param("audience") String audience,
                                        @Param("dmKey") String dmKey,
                                        @Param("before") LocalDateTime before,
                                        Pageable pageable);

    /** Oldest first, at or after {@code after} — what an open channel polls for (the caller drops ids it has). */
    @Query("SELECT m FROM ProjectMessage m WHERE " + IN_CHANNEL
            + " AND m.createdAt >= :after ORDER BY m.createdAt ASC, m.id ASC")
    List<ProjectMessage> findSince(@Param("profileId") String profileId,
                                   @Param("dm") boolean dm,
                                   @Param("clientId") Integer clientId,
                                   @Param("audience") String audience,
                                   @Param("dmKey") String dmKey,
                                   @Param("after") LocalDateTime after,
                                   Pageable pageable);

    /** Messages by others since the person last read — client-written ones included (they have no authorId). */
    @Query("SELECT COUNT(m) FROM ProjectMessage m WHERE " + IN_CHANNEL
            + " AND m.createdAt > :since AND (m.authorId IS NULL OR m.authorId <> :userId)")
    long countUnread(@Param("profileId") String profileId,
                     @Param("dm") boolean dm,
                     @Param("clientId") Integer clientId,
                     @Param("audience") String audience,
                     @Param("dmKey") String dmKey,
                     @Param("userId") String userId,
                     @Param("since") LocalDateTime since);

    @Query("SELECT m FROM ProjectMessage m WHERE m.id = :id AND " + IN_CHANNEL)
    Optional<ProjectMessage> findInChannel(@Param("id") String id,
                                           @Param("profileId") String profileId,
                                           @Param("dm") boolean dm,
                                           @Param("clientId") Integer clientId,
                                           @Param("audience") String audience,
                                           @Param("dmKey") String dmKey);

    /** Every channel the caller can see that has messages, with its latest time: [clientId, audience, dmKey, max]. */
    @Query("SELECT m.clientId, m.audience, m.dmKey, MAX(m.createdAt) FROM ProjectMessage m WHERE " + VISIBLE
            + " GROUP BY m.clientId, m.audience, m.dmKey")
    List<Object[]> findChannels(@Param("profileId") String profileId,
                                @Param("meFirst") String meFirst,
                                @Param("meLast") String meLast);

    /** Newest first across every channel the caller can see — the Activity feed. */
    @Query("SELECT m FROM ProjectMessage m WHERE " + VISIBLE + " AND " + IN_SCOPE + " AND m.createdAt < :before "
            + "ORDER BY m.createdAt DESC, m.id DESC")
    List<ProjectMessage> findActivity(@Param("profileId") String profileId,
                                      @Param("meFirst") String meFirst,
                                      @Param("meLast") String meLast,
                                      @Param("allChannels") boolean allChannels,
                                      @Param("projectIds") Collection<Integer> projectIds,
                                      @Param("before") LocalDateTime before,
                                      Pageable pageable);

    /** Text search across what the caller can see; {@code pattern} is a lower-cased LIKE pattern with '!' escaping. */
    @Query("SELECT m FROM ProjectMessage m WHERE " + VISIBLE + " AND " + IN_SCOPE
            + " AND LOWER(m.body) LIKE :pattern ESCAPE '!' ORDER BY m.createdAt DESC, m.id DESC")
    List<ProjectMessage> search(@Param("profileId") String profileId,
                                @Param("meFirst") String meFirst,
                                @Param("meLast") String meLast,
                                @Param("allChannels") boolean allChannels,
                                @Param("projectIds") Collection<Integer> projectIds,
                                @Param("pattern") String pattern,
                                Pageable pageable);

    /** Messages that @mention {@code meJson} (a one-element JSON array), newest first — the Threads feed. */
    @Query(value = "SELECT * FROM \"ProjectMessage\" m WHERE m.\"profileId\" = :profileId AND m.\"deletedAt\" IS NULL "
            + "AND m.mentions @> CAST(:meJson AS jsonb) AND m.\"createdAt\" < :before "
            + "AND (m.\"clientId\" IS NOT NULL OR m.\"dmKey\" = 'global' OR m.\"dmKey\" LIKE :meFirst "
            + "OR m.\"dmKey\" LIKE :meLast) "
            // IN_SCOPE, in SQL.
            + "AND (:allChannels = true OR m.\"dmKey\" IS NOT NULL "
            + "OR (m.audience <> 'CLIENT' AND m.\"clientId\" IN (:projectIds))) "
            + "ORDER BY m.\"createdAt\" DESC, m.id DESC LIMIT :limit", nativeQuery = true)
    List<ProjectMessage> findMentions(@Param("profileId") String profileId,
                                      @Param("meJson") String meJson,
                                      @Param("meFirst") String meFirst,
                                      @Param("meLast") String meLast,
                                      @Param("allChannels") boolean allChannels,
                                      @Param("projectIds") Collection<Integer> projectIds,
                                      @Param("before") LocalDateTime before,
                                      @Param("limit") int limit);
}
