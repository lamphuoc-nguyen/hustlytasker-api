package xyz.hustlytasker.integration.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.integration.entity.IntegrationToken;

import java.util.List;
import java.util.Optional;

@Repository
public interface IntegrationTokenRepository extends JpaRepository<IntegrationToken, String> {
    
    List<IntegrationToken> findByWorkspaceIdAndUserId(String workspaceId, String userId);

    Optional<IntegrationToken> findByWorkspaceIdAndUserIdAndProvider(String workspaceId, String userId, String provider);

    void deleteByWorkspaceIdAndUserIdAndProvider(String workspaceId, String userId, String provider);
}
