package xyz.hustlytasker.tenant.access.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.access.entity.MemberAccessChange;

import java.util.List;

@Repository
public interface MemberAccessChangeRepository extends JpaRepository<MemberAccessChange, String> {

    List<MemberAccessChange> findByWorkspaceIdAndTargetUserIdOrderByCreatedAtAsc(String workspaceId, String targetUserId);
}
