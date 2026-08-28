package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;

import java.util.List;
import java.util.Optional;

@Repository
public interface ProfileAccessRepository extends JpaRepository<ProfileAccess, String> {

    Optional<ProfileAccess> findByUserIdAndProfileId(String userId, String profileId);

    List<ProfileAccess> findByUserId(String userId);

    boolean existsByUserIdAndProfileId(String userId, String profileId);

    // Row-level data only — B4 (getProfileMembers) enriches with username/displayName/avatarUrl by
    // calling the user module's exposed service/repository per userId, not via a cross-module join
    // here (tenant must not query another module's table directly).
    List<ProfileAccess> findByProfileId(String profileId);

    // F03-2: đếm OWNER còn lại của 1 Profile cho ProfileMemberGuard.ensureNotLastOwner — đối xứng
    // với WorkspaceMemberRepository.countByWorkspaceIdAndRole ở cấp Workspace.
    long countByProfileIdAndRole(String profileId, ProfileRole role);

    // F09 D1 (msg#42 notifyProfileAdminsOfRequest) — lọc role NGAY trong query, cùng lý do
    // WorkspaceMemberRepository.findByWorkspaceIdAndRoleIn của F05: không kéo cả roster về rồi lọc
    // trong Java trên một đường có thể bị anonymous token gọi lặp lại (rate-limited nhưng vẫn công khai).
    List<ProfileAccess> findByProfileIdAndRoleIn(String profileId, java.util.Collection<ProfileRole> roles);
}
