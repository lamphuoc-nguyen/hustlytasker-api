package xyz.hustlytasker.task;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V108 ({@code V108__deadline_absolute_moment.sql}, deadline time zones) on the real migration chain (Flyway + JDBC, no
 * Spring context, pattern {@code InvoiceEditorMigrationIntegrationTest}): every Vietnam wall-time deadline becomes a UTC
 * moment — 00:00:00 = all day in Asia/Ho_Chi_Minh (end of that Vietnam day), any other time minus 7 hours — in the task,
 * its completion stamp, the sweep's marks (still matching their task), the C3 "on since" stamp and the client requests;
 * nothing else moves ({@code updatedAt} included), and a replay of the script converts nothing twice.
 */
@Testcontainers
class DeadlineTimeZoneMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final Timestamp EDITED = Timestamp.valueOf("2026-09-14 09:30:00");

    private static Flyway flyway(String url, String target) {
        var config = Flyway.configure()
                .dataSource(url, postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    @BeforeAll
    static void migrate() throws Exception {
        flyway(postgres.getJdbcUrl(), "101").migrate();
        try (Connection c = connect()) {
            exec(c, "SET session_replication_role = replica");
            task(c, "t_timed", Timestamp.valueOf("2026-10-29 18:00:00"), null);
            task(c, "t_allday", Timestamp.valueOf("2026-10-29 00:00:00"), null);
            task(c, "t_done", null, Timestamp.valueOf("2026-10-01 00:00:00"));
            task(c, "t_done_timed", null, Timestamp.valueOf("2026-10-01 20:15:00"));
            task(c, "t_none", null, null);
            mark(c, "t_allday", "REMIND_24H", "2026-10-29 00:00:00", "editor-1");
            mark(c, "t_timed", "OVERDUE_D1", "2026-10-29 18:00:00", "");
            // Exactly 7 hours apart: an in-place UPDATE would move the second onto the first before the first moved.
            mark(c, "t_timed", "OVERDUE_D1", "2026-10-30 01:00:00", "");
            exec(c, "INSERT INTO \"WorkspaceSettings\" (\"workspaceId\", \"markOverdueAndRemind\", \"markOverdueAndRemindSince\", "
                    + "\"updatedAt\") VALUES ('ws_c3', true, ?, ?), ('ws_off', false, NULL, ?)",
                    Timestamp.valueOf("2026-10-01 10:00:00"), EDITED, EDITED);
            request(c, "r_allday", Timestamp.valueOf("2026-11-05 00:00:00"));
            request(c, "r_timed", Timestamp.valueOf("2026-11-05 09:30:00"));
            request(c, "r_none", null);
            exec(c, "SET session_replication_role = origin");
        }
        flyway(postgres.getJdbcUrl(), "108").migrate();
    }

    @Test
    void taskDeadlinesBecomeUtcMoments_allDayAt0000_timedMinus7h() throws Exception {
        try (Connection c = connect()) {
            assertEquals("108", one(c, "SELECT max(version::int)::text FROM flyway_schema_history WHERE success"));
            assertTask(c, "t_timed", "2026-10-29 11:00:00", null, false, "Asia/Ho_Chi_Minh");
            assertTask(c, "t_allday", "2026-10-29 16:59:59", null, true, "Asia/Ho_Chi_Minh");
            // A completed task: its due date at completion converts the same way, and keeps how it read.
            assertTask(c, "t_done", null, "2026-10-01 16:59:59", true, "Asia/Ho_Chi_Minh");
            assertTask(c, "t_done_timed", null, "2026-10-01 13:15:00", false, "Asia/Ho_Chi_Minh");
            assertTask(c, "t_none", null, null, false, null);
            for (String id : new String[]{"t_timed", "t_allday", "t_done", "t_done_timed", "t_none"}) {
                assertEquals(EDITED, one(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = '" + id + "'"), id + " not edited");
            }
            // The touch trigger is back on for real edits.
            exec(c, "UPDATE \"Task\" SET title = 'edited' WHERE id = 't_none'");
            assertTrue(((Timestamp) one(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = 't_none'")).after(EDITED));
        }
    }

    @Test
    void theSweepMarksStillMatchTheirTask() throws Exception {
        try (Connection c = connect()) {
            assertEquals(List.of("2026-10-29 11:00:00", "2026-10-29 18:00:00"),
                    column(c, "SELECT to_char(deadline, 'YYYY-MM-DD HH24:MI:SS') FROM \"TaskDeadlineMark\" "
                            + "WHERE \"taskId\" = 't_timed' ORDER BY deadline"));
            assertEquals(Timestamp.valueOf("2026-10-29 16:59:59"),
                    one(c, "SELECT deadline FROM \"TaskDeadlineMark\" WHERE \"taskId\" = 't_allday'"));
            // m.deadline = t.deadline still holds for the current deadline: no reminder or notice goes out twice.
            assertEquals(2L, ((Number) one(c, "SELECT count(*) FROM \"TaskDeadlineMark\" m JOIN \"Task\" t "
                    + "ON t.id = m.\"taskId\" AND t.deadline = m.deadline")).longValue());
        }
    }

    @Test
    void theC3StampAndClientRequestsConvertToo_andUsersGetAZoneColumn() throws Exception {
        try (Connection c = connect()) {
            assertEquals(Timestamp.valueOf("2026-10-01 03:00:00"),
                    one(c, "SELECT \"markOverdueAndRemindSince\" FROM \"WorkspaceSettings\" WHERE \"workspaceId\" = 'ws_c3'"));
            assertNull(one(c, "SELECT \"markOverdueAndRemindSince\" FROM \"WorkspaceSettings\" WHERE \"workspaceId\" = 'ws_off'"));

            assertEquals(Timestamp.valueOf("2026-11-05 16:59:59"),
                    one(c, "SELECT \"desiredDeadline\" FROM \"ClientTaskRequest\" WHERE id = 'r_allday'"));
            assertEquals(Boolean.TRUE, one(c, "SELECT \"desiredDeadlineAllDay\" FROM \"ClientTaskRequest\" WHERE id = 'r_allday'"));
            assertEquals(Timestamp.valueOf("2026-11-05 02:30:00"),
                    one(c, "SELECT \"desiredDeadline\" FROM \"ClientTaskRequest\" WHERE id = 'r_timed'"));
            assertEquals(Boolean.FALSE, one(c, "SELECT \"desiredDeadlineAllDay\" FROM \"ClientTaskRequest\" WHERE id = 'r_timed'"));
            assertEquals("Asia/Ho_Chi_Minh",
                    one(c, "SELECT \"desiredDeadlineTimeZone\" FROM \"ClientTaskRequest\" WHERE id = 'r_timed'"));
            assertNull(one(c, "SELECT \"desiredDeadlineTimeZone\" FROM \"ClientTaskRequest\" WHERE id = 'r_none'"));

            assertEquals(1L, ((Number) one(c, "SELECT count(*) FROM information_schema.columns "
                    + "WHERE table_name = 'User' AND column_name = 'timeZone' AND is_nullable = 'YES'")).longValue());
        }
    }

    @Test
    void theScriptIsReplaySafe_nothingConvertsTwice() throws Exception {
        String script = new String(DeadlineTimeZoneMigrationIntegrationTest.class
                .getResourceAsStream("/db/migration/V108__deadline_absolute_moment.sql").readAllBytes(), StandardCharsets.UTF_8);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute(script);
            s.execute(script);
            assertTask(c, "t_timed", "2026-10-29 11:00:00", null, false, "Asia/Ho_Chi_Minh");
            assertTask(c, "t_allday", "2026-10-29 16:59:59", null, true, "Asia/Ho_Chi_Minh");
            assertEquals(Timestamp.valueOf("2026-10-01 03:00:00"),
                    one(c, "SELECT \"markOverdueAndRemindSince\" FROM \"WorkspaceSettings\" WHERE \"workspaceId\" = 'ws_c3'"));
            assertEquals(Timestamp.valueOf("2026-11-05 02:30:00"),
                    one(c, "SELECT \"desiredDeadline\" FROM \"ClientTaskRequest\" WHERE id = 'r_timed'"));
            assertEquals(3L, ((Number) one(c, "SELECT count(*) FROM \"TaskDeadlineMark\"")).longValue());
        }
    }

    @Test
    void aFreshDatabase_migratesTheWholeChainInOneGo() throws Exception {
        try (Connection c = connect()) {
            exec(c, "CREATE DATABASE fresh_chain_tz");
        }
        String freshUrl = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/fresh_chain_tz$1");
        flyway(freshUrl, null).migrate();
        try (Connection c = DriverManager.getConnection(freshUrl, postgres.getUsername(), postgres.getPassword())) {
            assertEquals(5L, ((Number) one(c, "SELECT count(*) FROM information_schema.columns WHERE "
                    + "(table_name = 'Task' AND column_name IN ('deadlineAllDay', 'deadlineTimeZone')) OR "
                    + "(table_name = 'ClientTaskRequest' AND column_name IN ('desiredDeadlineAllDay', 'desiredDeadlineTimeZone')) OR "
                    + "(table_name = 'User' AND column_name = 'timeZone')")).longValue());
        }
    }

    // ---- fixture helpers -----------------------------------------------------------------------------------------------

    private static void assertTask(Connection c, String id, String deadline, String atCompletion, boolean allDay, String zone)
            throws SQLException {
        assertEquals(deadline == null ? null : Timestamp.valueOf(deadline),
                one(c, "SELECT deadline FROM \"Task\" WHERE id = '" + id + "'"), id + ".deadline");
        assertEquals(atCompletion == null ? null : Timestamp.valueOf(atCompletion),
                one(c, "SELECT \"deadlineAtCompletion\" FROM \"Task\" WHERE id = '" + id + "'"), id + ".deadlineAtCompletion");
        assertEquals(allDay, one(c, "SELECT \"deadlineAllDay\" FROM \"Task\" WHERE id = '" + id + "'"), id + ".deadlineAllDay");
        assertEquals(zone, one(c, "SELECT \"deadlineTimeZone\" FROM \"Task\" WHERE id = '" + id + "'"), id + ".deadlineTimeZone");
    }

    private static void task(Connection c, String id, Timestamp deadline, Timestamp atCompletion) throws SQLException {
        exec(c, "INSERT INTO \"Task\" (id, title, status, value, deadline, \"deadlineAtCompletion\", \"createdAt\", \"updatedAt\") "
                + "VALUES (?, ?, 'Đang thực hiện', 0, ?, ?, ?, ?)", id, id, deadline, atCompletion, EDITED, EDITED);
    }

    private static void mark(Connection c, String taskId, String kind, String deadline, String userId) throws SQLException {
        exec(c, "INSERT INTO \"TaskDeadlineMark\" (\"taskId\", kind, deadline, \"userId\") VALUES (?, ?, ?, ?)",
                taskId, kind, Timestamp.valueOf(deadline), userId);
    }

    private static void request(Connection c, String id, Timestamp desired) throws SQLException {
        exec(c, "INSERT INTO \"ClientTaskRequest\" (id, \"profileId\", \"workspaceId\", title, \"desiredDeadline\", \"updatedAt\") "
                + "VALUES (?, 'prof', 'ws', ?, ?, ?)", id, id, desired, EDITED);
    }

    private static void exec(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.execute();
        }
    }

    private static Object one(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), sql);
            return rs.getObject(1);
        }
    }

    private static List<String> column(Connection c, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return values;
    }
}
