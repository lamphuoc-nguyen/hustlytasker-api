package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.task.entity.ProjectFolder;

import java.util.List;
import java.util.Optional;

/** Every query carries {@code workspaceId} — a folder id from another workspace matches nothing (probe-safe 404). */
public interface ProjectFolderRepository extends JpaRepository<ProjectFolder, String> {

    List<ProjectFolder> findByWorkspaceIdOrderBySortOrderAscNameAsc(String workspaceId);

    List<ProjectFolder> findByWorkspaceIdAndClientIdOrderBySortOrderAscNameAsc(String workspaceId, Integer clientId);

    Optional<ProjectFolder> findByIdAndWorkspaceId(String id, String workspaceId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select f from ProjectFolder f where f.id = :id and f.workspaceId = :workspaceId")
    Optional<ProjectFolder> findLockedByIdAndWorkspaceId(String id, String workspaceId);

    long countByWorkspaceIdAndClientId(String workspaceId, Integer clientId);

    boolean existsByWorkspaceIdAndClientIdAndNameIgnoreCase(String workspaceId, Integer clientId, String name);

    boolean existsByWorkspaceIdAndClientIdAndNameIgnoreCaseAndIdNot(String workspaceId, Integer clientId, String name,
                                                                   String id);
}
