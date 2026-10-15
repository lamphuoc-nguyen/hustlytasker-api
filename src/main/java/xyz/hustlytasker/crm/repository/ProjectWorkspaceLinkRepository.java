package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.crm.entity.ProjectWorkspaceLink;

import java.util.List;
import java.util.Optional;

/** Video review R3 (V91) — a workspace's own "Links" card of a project. Every lookup names the workspace. */
@Repository
public interface ProjectWorkspaceLinkRepository extends JpaRepository<ProjectWorkspaceLink, String> {

    /** Oldest first — the card lists links in the order they were added (converted rows keep the original's time). */
    List<ProjectWorkspaceLink> findByWorkspaceIdAndClientIdOrderByCreatedAtAscIdAsc(String workspaceId, Integer clientId);

    long countByWorkspaceIdAndClientId(String workspaceId, Integer clientId);

    /** Probe-safe lookup: another workspace's (or project's) link id reads exactly like a missing one. */
    Optional<ProjectWorkspaceLink> findByIdAndWorkspaceIdAndClientId(String id, String workspaceId, Integer clientId);
}
