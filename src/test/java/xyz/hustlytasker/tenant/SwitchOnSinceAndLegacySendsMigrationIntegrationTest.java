package xyz.hustlytasker.tenant;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V75 on the real migration chain (Flyway + JDBC, no Spring context): migrate to V74, write rows the way a database has them
 * before this release, migrate to V75, read them back.
 * <ul>
 *   <li>the T5 / C3 "on since" stamps: a workspace with the switch on starts counting at the migration, one with it off has
 *       no stamp;</li>
 *   <li>the legacy client-group tasks (moved into A5/A6/A7 by a plain status change, no send row): one TASK_SENT_TO_CLIENT
 *       row per live head, so the portal keeps showing them; a task that was really sent, a task outside the client group,
 *       an archived task, a deleted cut and a cut without a version get none.</li>
 * </ul>
 */
@Testcontainers
class SwitchOnSinceAndLegacySendsMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String A2 = "Đã nộp video (nội bộ)";
    private static final String A5 = "Đã gửi video (khách)";
    private static final String A6 = "Đã nhận feedback (khách)";
    private static final String A7 = "Đã sửa feedback (khách)";

    private static Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    @Test
    void v75_stampsTheSwitchesThatAreOn_andGivesLegacyClientTasksASendRowPerLiveHead() throws Exception {
        flyway("74").migrate();
        try (Connection c = connect()) {
            // Fixture rows only: foreign keys (folders, users, versions) are not what this test is about.
            exec(c, "SET session_replication_role = replica");
            for (String ws : List.of("ws_on", "ws_off")) {
                exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", status) VALUES (?, ?, now(), 'ACTIVE')", ws, ws);
            }
            exec(c, "INSERT INTO \"WorkspaceSettings\" (\"workspaceId\", \"remindWhenIdle\", \"markOverdueAndRemind\", "
                    + "\"updatedAt\") VALUES ('ws_on', true, true, now())");
            exec(c, "INSERT INTO \"WorkspaceSettings\" (\"workspaceId\", \"updatedAt\") VALUES ('ws_off', now())");

            task(c, "t_legacy_a5", A5, false);
            asset(c, "a_live", "t_legacy_a5", "v_a_live", false);
            asset(c, "a_deleted", "t_legacy_a5", "v_a_deleted", true);
            asset(c, "a_no_version", "t_legacy_a5", null, false);
            task(c, "t_legacy_a6", A6, false);
            asset(c, "b_live", "t_legacy_a6", "v_b_live", false);
            task(c, "t_legacy_a7", A7, false);
            asset(c, "c_live", "t_legacy_a7", "v_c_live", false);
            // Really sent: its unsent second output stays hidden (R5).
            task(c, "t_sent", A5, false);
            asset(c, "d_sent", "t_sent", "v_d_sent", false);
            asset(c, "d_unsent", "t_sent", "v_d_unsent", false);
            exec(c, "INSERT INTO \"ReviewActivity\" (id, type, \"workspaceId\", \"taskId\", \"assetId\") "
                    + "VALUES ('ra_sent', 'TASK_SENT_TO_CLIENT', 'ws_on', 't_sent', 'd_sent')");
            task(c, "t_internal", A2, false);
            asset(c, "e_live", "t_internal", "v_e_live", false);
            task(c, "t_archived", A6, true);
            asset(c, "f_live", "t_archived", "v_f_live", false);
        }

        flyway("75").migrate();

        try (Connection c = connect()) {
            Map<String, Object> on = settings(c, "ws_on");
            assertNotNull(on.get("remindWhenIdleSince"), "T5 on: counts from the migration");
            assertNotNull(on.get("markOverdueAndRemindSince"), "C3 on: counts from the migration");
            Map<String, Object> off = settings(c, "ws_off");
            assertNull(off.get("remindWhenIdleSince"));
            assertNull(off.get("markOverdueAndRemindSince"));

            List<String[]> sends = sends(c);
            assertEquals(List.of("a_live|v_a_live|t_legacy_a5", "b_live|v_b_live|t_legacy_a6",
                            "c_live|v_c_live|t_legacy_a7", "d_sent|null|t_sent"),
                    sends.stream().map(r -> r[0] + "|" + r[1] + "|" + r[2]).sorted().toList());
            assertTrue(sends.stream().filter(r -> !"d_sent".equals(r[0])).allMatch(r -> "V75".equals(r[3])),
                    "each backfilled row says so");

            // Running the backfill again (a manual re-run) adds nothing: every client-group task now has a send row.
            int before = sends.size();
            exec(c, backfillSql());
            assertEquals(before, sends(c).size());
        }
    }

    /** The INSERT of V75, read back from the migration file itself. */
    private static String backfillSql() throws Exception {
        String sql = new String(SwitchOnSinceAndLegacySendsMigrationIntegrationTest.class.getResourceAsStream(
                "/db/migration/V75__switch_on_since_stamps_and_legacy_client_sends.sql").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        int start = sql.indexOf("INSERT INTO \"ReviewActivity\"");
        return sql.substring(start, sql.indexOf(';', start));
    }

    private static void task(Connection c, String id, String status, boolean archived) throws SQLException {
        exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", \"updatedAt\") "
                + "VALUES (?, ?, ?, 'ws_on', ?, now())", id, "Task " + id, status, archived);
    }

    private static void asset(Connection c, String id, String taskId, String headId, boolean deleted) throws SQLException {
        exec(c, "INSERT INTO \"ReviewAsset\" (id, \"folderId\", \"workspaceId\", \"taskId\", name, \"mediaKind\", "
                        + "\"currentVersionId\", \"createdById\", \"deletedAt\", \"updatedAt\") "
                        + "VALUES (?, 'folder', 'ws_on', ?, ?, 'VIDEO', ?, 'editor', "
                        + (deleted ? "now()" : "NULL") + ", now())",
                id, taskId, "Cut " + id, headId);
    }

    private static Map<String, Object> settings(Connection c, String ws) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT \"remindWhenIdleSince\", \"markOverdueAndRemindSince\" "
                + "FROM \"WorkspaceSettings\" WHERE \"workspaceId\" = ?")) {
            ps.setString(1, ws);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), ws);
                java.util.HashMap<String, Object> row = new java.util.HashMap<>();
                row.put("remindWhenIdleSince", rs.getObject("remindWhenIdleSince"));
                row.put("markOverdueAndRemindSince", rs.getObject("markOverdueAndRemindSince"));
                return row;
            }
        }
    }

    /** Every TASK_SENT_TO_CLIENT row: assetId, versionId, taskId, meta->>'backfill'. */
    private static List<String[]> sends(Connection c) throws SQLException {
        List<String[]> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT \"assetId\", \"versionId\", \"taskId\", meta->>'backfill' "
                + "FROM \"ReviewActivity\" WHERE type = 'TASK_SENT_TO_CLIENT'");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)});
            }
        }
        return out;
    }

    private static void exec(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.execute();
        }
    }
}
