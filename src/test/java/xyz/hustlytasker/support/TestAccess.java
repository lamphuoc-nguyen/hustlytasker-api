package xyz.hustlytasker.support;

import org.springframework.jdbc.core.JdbcTemplate;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

/** Explicit grants for legacy regression fixtures. New-role default/denial tests do not use these presets. */
public final class TestAccess {
    private TestAccess() {}

    /** Payroll/finance workflow fixtures exercise an authorized Supervisor; ordinary Editors remain ungranted. */
    public static WorkspaceMember withMoney(JdbcTemplate jdbc, WorkspaceMember member) {
        return withPermissions(jdbc, member, "VIEW_MONEY");
    }

    public static WorkspaceMember withPermissions(JdbcTemplate jdbc, WorkspaceMember member, String... permissions) {
        if (member.getRole() == WorkspaceRole.ADMIN) {
            for (String permission : permissions) grant(jdbc, member, permission);
        }
        return member;
    }

    public static void grant(JdbcTemplate jdbc, WorkspaceMember member, String permission) {
        grant(jdbc, member.getWorkspaceId(), member.getUserId(), permission);
    }

    public static void grant(JdbcTemplate jdbc, String workspaceId, String userId, String permission) {
        jdbc.update("""
                INSERT INTO "MemberAccessGrant" (id, "workspaceId", "userId", permission, mode, source)
                VALUES (gen_random_uuid()::text, ?, ?, ?, 'WORKSPACE', 'OWNER_DIRECT') ON CONFLICT DO NOTHING
                """, workspaceId, userId, permission);
    }
}
