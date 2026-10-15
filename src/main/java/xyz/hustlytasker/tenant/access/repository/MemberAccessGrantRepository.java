package xyz.hustlytasker.tenant.access.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.access.entity.GrantSource;
import xyz.hustlytasker.tenant.access.entity.MemberAccessGrant;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MemberAccessGrantRepository extends JpaRepository<MemberAccessGrant, String> {

    List<MemberAccessGrant> findByWorkspaceIdAndUserId(String workspaceId, String userId);

    List<MemberAccessGrant> findByWorkspaceIdAndUserIdIn(String workspaceId, Collection<String> userIds);

    Optional<MemberAccessGrant> findByWorkspaceIdAndUserIdAndPermissionAndSourceIn(String workspaceId, String userId,
                                                                                    AccessPermission permission,
                                                                                    Collection<GrantSource> sources);
}
