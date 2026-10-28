package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.crm.entity.ProjectWorkspaceBrief;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Video review R3 (V90) — a workspace's Brief of a project, written ONLY through the two compare-and-set statements below
 * (never an entity save), so of two saves made from the same revision exactly one wins and the other gets 1616.
 */
@Repository
public interface ProjectWorkspaceBriefRepository extends JpaRepository<ProjectWorkspaceBrief, ProjectWorkspaceBrief.Key> {

    Optional<ProjectWorkspaceBrief> findByClientIdAndWorkspaceId(Integer clientId, String workspaceId);

    /** The first save of a workspace's brief (base revision 0): revision 1, or nothing when a row exists already. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "INSERT INTO \"ProjectWorkspaceBrief\" (\"clientId\", \"workspaceId\", \"profileId\", content, revision, "
            + "\"updatedAt\", \"updatedById\") VALUES (:clientId, :workspaceId, :profileId, :content, 1, :now, :by) "
            + "ON CONFLICT (\"clientId\", \"workspaceId\") DO NOTHING", nativeQuery = true)
    int insertFirst(@Param("clientId") Integer clientId, @Param("workspaceId") String workspaceId,
                    @Param("profileId") String profileId, @Param("content") String content,
                    @Param("now") LocalDateTime now, @Param("by") String updatedById);

    /** Any later save: applies only while the stored revision still equals the caller's base revision. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE \"ProjectWorkspaceBrief\" SET content = :content, revision = revision + 1, \"updatedAt\" = :now, "
            + "\"updatedById\" = :by WHERE \"clientId\" = :clientId AND \"workspaceId\" = :workspaceId "
            + "AND revision = :baseRevision", nativeQuery = true)
    int updateIfRevision(@Param("clientId") Integer clientId, @Param("workspaceId") String workspaceId,
                         @Param("content") String content, @Param("baseRevision") long baseRevision,
                         @Param("now") LocalDateTime now, @Param("by") String updatedById);
}
