package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossProfileQuery;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.ProfileInvitation;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** The agency twin of {@link WorkspaceInvitationRepository}: same probe-proof lookups, same CAS. */
@Repository
public interface ProfileInvitationRepository extends JpaRepository<ProfileInvitation, String> {

    Optional<ProfileInvitation> findByIdAndInvitedUserId(String id, String invitedUserId);

    Optional<ProfileInvitation> findByIdAndProfileId(String id, String profileId);

    Optional<ProfileInvitation> findByProfileIdAndInvitedUserIdAndStatus(
            String profileId, String invitedUserId, InvitationStatus status);

    @CrossProfileQuery("The invitee's own open invitations, across every agency that invited them: the right axis here is "
            + "invitedUserId, the same shape as WorkspaceInvitationRepository's list across workspaces.")
    List<ProfileInvitation> findByInvitedUserIdAndStatusAndExpiresAtAfter(
            String invitedUserId, InvitationStatus status, LocalDateTime now);

    List<ProfileInvitation> findByProfileIdOrderByCreatedAtDesc(String profileId);

    List<ProfileInvitation> findByProfileIdAndStatusOrderByCreatedAtDesc(String profileId, InvitationStatus status);

    /** Same CAS as {@link WorkspaceInvitationRepository#casUpdateStatus}: two answers to one invitation cannot both win. */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ProfileInvitation i SET i.status = :newStatus, i.respondedAt = :respondedAt "
            + "WHERE i.id = :id AND i.status = :expectedStatus")
    int casUpdateStatus(@Param("id") String id,
                        @Param("expectedStatus") InvitationStatus expectedStatus,
                        @Param("newStatus") InvitationStatus newStatus,
                        @Param("respondedAt") LocalDateTime respondedAt);

    /** Removal from the agency clears their invitations too, as it does their folder ones. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM ProfileInvitation i WHERE i.invitedUserId = :userId AND i.profileId = :profileId")
    int deleteByInvitedUserIdAndProfileId(@Param("userId") String userId, @Param("profileId") String profileId);
}
