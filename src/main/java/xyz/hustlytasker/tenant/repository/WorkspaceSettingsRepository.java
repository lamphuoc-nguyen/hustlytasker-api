package xyz.hustlytasker.tenant.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;

import java.util.Optional;

/** Keyed by {@code workspaceId} — every read is a single-row lookup of the workspace's own settings. */
public interface WorkspaceSettingsRepository extends JpaRepository<WorkspaceSettings, String> {

    /**
     * The row for a save, locked until the transaction ends: two admins saving at once take turns, so the second diffs
     * against what the first committed (the entity has no {@code @Version} and every save writes the whole row).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM WorkspaceSettings s WHERE s.workspaceId = :workspaceId")
    Optional<WorkspaceSettings> findForUpdate(@Param("workspaceId") String workspaceId);

    /**
     * A workspace's first save: its row, on the defaults, so there is a row to lock. The column defaults (V33, V46, V52,
     * V66, and V70 — every automation switch off) are {@link WorkspaceSettings#defaults}. A concurrent first save that
     * inserted it first is absorbed.
     */
    @Modifying
    @Query(value = "INSERT INTO \"WorkspaceSettings\" (\"workspaceId\") VALUES (:workspaceId) "
            + "ON CONFLICT (\"workspaceId\") DO NOTHING", nativeQuery = true)
    int insertDefaultsIfMissing(@Param("workspaceId") String workspaceId);
}
