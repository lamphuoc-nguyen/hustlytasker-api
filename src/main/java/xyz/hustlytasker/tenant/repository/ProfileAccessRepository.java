package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.ProfileAccess;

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
}
