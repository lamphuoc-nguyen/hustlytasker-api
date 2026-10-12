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
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * V70 — owner decision 2026-10-04: every automation switch defaults OFF, and EVERY existing workspace is switched off too
 * (including agencies that had turned T1-T3 on themselves). The real migration chain on a real Postgres: migrate to V69,
 * write rows the way agencies have them today, migrate to V70, read them back. No Spring context: only Flyway and JDBC.
 */
@Testcontainers
class AutomationSwitchesDefaultOffMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final List<String> SWITCHES = List.of("moveToReviewWhenReady", "moveOnClientChanges",
            "markOverdueAndRemind", "advanceParentOnOutputsApproved", "reopenAfterClientFeedback",
            "autoSubmitRevisedVersions", "lockStatusForEditors", "remindWhenIdle");

    private static final LocalDateTime SAVED_AT = LocalDateTime.of(2026, 9, 20, 10, 0);
    private static final LocalDateTime T2_SINCE = LocalDateTime.of(2026, 9, 1, 0, 0);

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
    void v70_turnsEverySwitchOffForEveryExistingWorkspaceAndMakesOffTheColumnDefault() throws Exception {
        flyway("69").migrate();
        try (Connection c = connect()) {
            workspace(c, "ws_all_on");
            workspace(c, "ws_v66_defaults");
            workspace(c, "ws_after_v70");
            // An agency that turned everything on, with its own team permissions and T5 sub-items.
            exec(c, """
                    INSERT INTO "WorkspaceSettings" ("workspaceId", "extendedEditorPermissions", "supervisorReviewEveryRound",
                        "clientDownloadPolicy", "moveToReviewWhenReady", "moveOnClientChanges", "markOverdueAndRemind",
                        "advanceParentOnOutputsApproved", "reopenAfterClientFeedback", "reopenAfterClientFeedbackSince",
                        "autoSubmitRevisedVersions", "lockStatusForEditors", "remindWhenIdle",
                        "idleManagerReviewEnabled", "idleManagerReviewDays", "idleEditorFixEnabled", "idleEditorFixDays",
                        "idleClientEnabled", "idleClientDays", "updatedById", "updatedAt")
                    VALUES ('ws_all_on', true, false, 'MANUAL', true, true, true, true, true, ?, true, true, true,
                        false, 4, true, 5, false, 6, 'admin_1', ?)
                    """, Timestamp.valueOf(T2_SINCE), Timestamp.valueOf(SAVED_AT));
            // A row saved before V70 on the V66 column defaults: C1-C3 on.
            exec(c, "INSERT INTO \"WorkspaceSettings\" (\"workspaceId\") VALUES ('ws_v66_defaults')");
            assertEquals(true, row(c, "ws_v66_defaults").get("moveToReviewWhenReady"), "V66 default was on");
        }

        flyway("70").migrate();

        try (Connection c = connect()) {
            for (String ws : List.of("ws_all_on", "ws_v66_defaults")) {
                Map<String, Object> row = row(c, ws);
                for (String sw : SWITCHES) {
                    assertEquals(false, row.get(sw), ws + "." + sw);
                }
                assertNull(row.get("reopenAfterClientFeedbackSince"), ws + ": T2's start is cleared with T2");
            }
            // Everything that is not an automation switch is left as the agency saved it, and so is the row's authorship.
            Map<String, Object> agency = row(c, "ws_all_on");
            assertEquals(true, agency.get("extendedEditorPermissions"));
            assertEquals(false, agency.get("supervisorReviewEveryRound"));
            assertEquals("MANUAL", agency.get("clientDownloadPolicy"));
            assertEquals(false, agency.get("idleManagerReviewEnabled"));
            assertEquals(4, agency.get("idleManagerReviewDays"));
            assertEquals(true, agency.get("idleEditorFixEnabled"));
            assertEquals(5, agency.get("idleEditorFixDays"));
            assertEquals(false, agency.get("idleClientEnabled"));
            assertEquals(6, agency.get("idleClientDays"));
            assertEquals("admin_1", agency.get("updatedById"));
            assertEquals(Timestamp.valueOf(SAVED_AT), agency.get("updatedAt"));

            // The first save's INSERT of the id alone (WorkspaceSettingsRepository.insertDefaultsIfMissing) now lands
            // with every switch off, the T5 sub-items enabled at 1 / 1 / 3 days.
            exec(c, "INSERT INTO \"WorkspaceSettings\" (\"workspaceId\") VALUES ('ws_after_v70')");
            Map<String, Object> fresh = row(c, "ws_after_v70");
            for (String sw : SWITCHES) {
                assertEquals(false, fresh.get(sw), "column default of " + sw);
            }
            assertEquals(true, fresh.get("idleManagerReviewEnabled"));
            assertEquals(1, fresh.get("idleManagerReviewDays"));
            assertEquals(1, fresh.get("idleEditorFixDays"));
            assertEquals(3, fresh.get("idleClientDays"));
        }
    }

    private static void workspace(Connection c, String id) throws SQLException {
        exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", status) VALUES (?, ?, now(), 'ACTIVE')", id, "WS " + id);
    }

    private static void exec(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    private static Map<String, Object> row(Connection c, String workspaceId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM \"WorkspaceSettings\" WHERE \"workspaceId\" = ?")) {
            ps.setString(1, workspaceId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AssertionError("no settings row for " + workspaceId);
                }
                Map<String, Object> out = new LinkedHashMap<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    out.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                }
                return out;
            }
        }
    }
}
