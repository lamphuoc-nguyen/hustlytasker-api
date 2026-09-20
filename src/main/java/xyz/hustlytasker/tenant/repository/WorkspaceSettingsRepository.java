package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;

/** Keyed by {@code workspaceId} — every read is a single-row lookup of the workspace's own settings. */
public interface WorkspaceSettingsRepository extends JpaRepository<WorkspaceSettings, String> {
}
