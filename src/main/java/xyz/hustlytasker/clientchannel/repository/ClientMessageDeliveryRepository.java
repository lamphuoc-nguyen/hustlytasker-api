package xyz.hustlytasker.clientchannel.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.clientchannel.entity.ClientMessageDelivery;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface ClientMessageDeliveryRepository extends JpaRepository<ClientMessageDelivery, String> {

    /**
     * Claims (event, person, channel) before the channel is called: 1 = this caller sends, 0 = someone already did (or is
     * doing it). The UNIQUE constraint decides, not a read-then-write — two instances, a retried listener or the same
     * person twice in one call all end with one message.
     */
    @Modifying
    @Query(value = """
            INSERT INTO "ClientMessageDelivery"
                   (id, "workspaceId", "taskId", "contactId", "recipientKey", channel, kind, "eventKey", status, "createdAt")
            VALUES (:id, :workspaceId, :taskId, :contactId, :recipientKey, :channel, :kind, :eventKey, 'PENDING', :now)
            ON CONFLICT ("eventKey", "recipientKey", channel) DO NOTHING
            """, nativeQuery = true)
    int claim(@Param("id") String id,
              @Param("workspaceId") String workspaceId,
              @Param("taskId") String taskId,
              @Param("contactId") String contactId,
              @Param("recipientKey") String recipientKey,
              @Param("channel") String channel,
              @Param("kind") String kind,
              @Param("eventKey") String eventKey,
              @Param("now") LocalDateTime now);

    /** The outcome of a claimed row. */
    @Modifying
    @Query(value = "UPDATE \"ClientMessageDelivery\" d SET status = :status, error = :error WHERE d.id = :id",
            nativeQuery = true)
    int finish(@Param("id") String id, @Param("status") String status, @Param("error") String error);

    /** A task's deliveries, oldest first — what the agency (and the tests) can see was sent. */
    List<ClientMessageDelivery> findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(String workspaceId, String taskId);

    /** One event's deliveries. */
    List<ClientMessageDelivery> findByWorkspaceIdAndEventKeyOrderByCreatedAtAscIdAsc(String workspaceId, String eventKey);
}
