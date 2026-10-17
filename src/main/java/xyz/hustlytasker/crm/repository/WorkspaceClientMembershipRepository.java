package xyz.hustlytasker.crm.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashSet;
import java.util.Set;

/** Explicit navigation membership plus current grounded work. It never grants resource or money permission. */
@Repository
@RequiredArgsConstructor
public class WorkspaceClientMembershipRepository {
    private final JdbcTemplate jdbc;

    public Set<Integer> visibleClientIds(String workspaceId, String profileId) {
        return new HashSet<>(jdbc.queryForList("""
                WITH RECURSIVE present(id) AS (
                    SELECT c.id FROM "Client" c
                    WHERE c."profileId" = ? AND c.status = 'ACTIVE' AND (
                      EXISTS (SELECT 1 FROM "WorkspaceClientMembership" m
                              WHERE m."workspaceId" = ? AND m."clientId" = c.id AND m."profileId" = c."profileId")
                      OR EXISTS (SELECT 1 FROM "Task" t WHERE t."workspaceId" = ? AND t."clientId" = c.id)
                      OR EXISTS (SELECT 1 FROM "ProjectFolder" f
                                 WHERE f."workspaceId" = ? AND f."clientId" = c.id AND f."deletedAt" IS NULL))
                    UNION
                    SELECT parent.id FROM present p JOIN "Client" child ON child.id = p.id
                    JOIN "Client" parent ON parent.id = child."parentId"
                    WHERE parent."profileId" = ? AND parent.status = 'ACTIVE'
                ) SELECT id FROM present
                """, Integer.class, profileId, workspaceId, workspaceId, workspaceId, profileId));
    }

    /** Caller has checked workspace admin, profile admin, same profile and ACTIVE client. Concurrent adds are harmless. */
    public void include(String workspaceId, Integer clientId, String profileId, String callerId, String origin) {
        jdbc.update("""
                INSERT INTO "WorkspaceClientMembership" ("workspaceId", "clientId", "profileId", "createdById", origin)
                SELECT w.id, c.id, w."profileId", ?, ? FROM "Workspace" w JOIN "Client" c ON c."profileId" = w."profileId"
                WHERE w.id = ? AND c.id = ? AND w."profileId" = ? AND c.status = 'ACTIVE'
                ON CONFLICT ("workspaceId", "clientId") DO NOTHING
                """, callerId, origin, workspaceId, clientId, profileId);
    }
}
