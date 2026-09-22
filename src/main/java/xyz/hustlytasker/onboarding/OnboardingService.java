package xyz.hustlytasker.onboarding;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.util.Map;

/**
 * VX-E02. One read of the agency's own rows — every sub-select is bounded by the profile (directly, or through its
 * workspaces). EXISTS stops at the first match, so this stays cheap however much work the agency has.
 * The example brand (VX-E03) is not the agency's client: it never ticks "Add your client" and is never offered as the
 * brand or task to continue with. Real work done inside it (an upload, a link) still counts — it happened.
 */
@Service
@RequiredArgsConstructor
public class OnboardingService {

    private static final String PROGRESS_SQL = """
            WITH ws AS (SELECT id FROM "Workspace" WHERE "profileId" = :profileId)
            SELECT
              EXISTS (SELECT 1 FROM "Client" c WHERE c."profileId" = :profileId AND c."parentId" IS NULL
                      AND c.status = 'ACTIVE' AND c."deletedAt" IS NULL AND NOT c."isSample") AS brand,
              EXISTS (SELECT 1 FROM "ReviewVersion" v JOIN "ReviewAsset" a ON a.id = v."assetId"
                      WHERE a."workspaceId" IN (SELECT id FROM ws) AND a."taskId" IS NOT NULL
                      AND a."deletedAt" IS NULL) AS deliverable,
              (EXISTS (SELECT 1 FROM "ClientShareLink" l WHERE l."profileId" = :profileId)
               OR EXISTS (SELECT 1 FROM "ShareLink" s WHERE s."workspaceId" IN (SELECT id FROM ws))) AS client_access,
              (EXISTS (SELECT 1 FROM "Task" t WHERE t."workspaceId" IN (SELECT id FROM ws)
                       AND t."clientReviewedAt" IS NOT NULL)
               OR EXISTS (SELECT 1 FROM "TaskComment" tc JOIN "Task" t ON t.id = tc."taskId"
                          WHERE t."workspaceId" IN (SELECT id FROM ws) AND tc."authorType" = 'CLIENT'
                          AND tc."isDeleted" = false)
               OR EXISTS (SELECT 1 FROM "ReviewComment" rc JOIN "ReviewVersion" v ON v.id = rc."versionId"
                          WHERE v."workspaceId" IN (SELECT id FROM ws) AND rc."guestSessionId" IS NOT NULL))
                AS client_feedback,
              (SELECT c.id FROM "Client" c WHERE c."profileId" = :profileId AND c."parentId" IS NULL
                 AND c.status = 'ACTIVE' AND c."deletedAt" IS NULL AND c."brandKind" = 'CLIENT'
                 AND NOT c."isSample"
               ORDER BY c."sortOrder", c.id LIMIT 1) AS brand_id,
              (SELECT t.id FROM "Task" t WHERE t."workspaceId" IN (SELECT id FROM ws) AND t."isArchived" = false
                 AND NOT EXISTS (SELECT 1 FROM "Client" sc LEFT JOIN "Client" sp ON sp.id = sc."parentId"
                                 WHERE sc.id = t."clientId" AND (sc."isSample" OR COALESCE(sp."isSample", false)))
               ORDER BY t."createdAt" DESC LIMIT 1) AS task_id
            """;

    private final ProfileAccessService profileAccessService;
    private final NamedParameterJdbcTemplate jdbc;

    /** Team members of the agency (ProfileRole USER+); clients and outsiders get the generic profile denial. */
    @Transactional(readOnly = true)
    public OnboardingProgress progress(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.USER);
        return jdbc.queryForObject(PROGRESS_SQL, Map.of("profileId", profileId), (rs, i) -> new OnboardingProgress(
                rs.getBoolean("brand"),
                rs.getBoolean("deliverable"),
                rs.getBoolean("client_access"),
                rs.getBoolean("client_feedback"),
                (Integer) rs.getObject("brand_id"),
                rs.getString("task_id")));
    }
}
