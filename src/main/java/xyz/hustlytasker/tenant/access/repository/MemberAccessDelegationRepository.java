package xyz.hustlytasker.tenant.access.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.access.entity.MemberAccessDelegation;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MemberAccessDelegationRepository extends JpaRepository<MemberAccessDelegation, String> {

    /** The Supervisor's active delegation ("MemberAccessDelegation_active_key" keeps it to one). */
    Optional<MemberAccessDelegation> findByWorkspaceIdAndSupervisorUserIdAndRevokedAtIsNull(String workspaceId,
                                                                                           String supervisorUserId);

    List<MemberAccessDelegation> findByWorkspaceIdAndIdIn(String workspaceId, Collection<String> ids);
}
