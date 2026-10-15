package xyz.hustlytasker.tenant.access.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.access.entity.SupervisorManagedProject;

import java.util.Collection;
import java.util.List;

@Repository
public interface SupervisorManagedProjectRepository
        extends JpaRepository<SupervisorManagedProject, SupervisorManagedProject.Key> {

    List<SupervisorManagedProject> findByWorkspaceIdAndUserId(String workspaceId, String userId);

    List<SupervisorManagedProject> findByWorkspaceIdAndUserIdIn(String workspaceId, Collection<String> userIds);
}
